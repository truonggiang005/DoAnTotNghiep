"""
main.py: API nội bộ FastAPI cho hệ thống xác thực khuôn mặt và tối ưu lịch thi (OR-Tools CP-SAT).
Chỉ nhận request từ Spring Boot (kiểm tra X-Internal-Token).
"""

import hmac
import json
import os
import time
from collections import defaultdict
from fastapi import Depends, FastAPI, File, Form, Header, HTTPException, UploadFile, status
from ortools.sat.python import cp_model
from pydantic import BaseModel

from face import (
    extract_embedding,
    get_runtime_status,
    measure_liveness,
    measure_photo_quality,
    verify_face_1_to_1,
)

INTERNAL_TOKEN = os.getenv("FACE_INTERNAL_TOKEN", "dev-internal-token-change-me")
MAX_UPLOAD_BYTES = 10 * 1024 * 1024

app = FastAPI(
    title="Exam Face & Schedule API",
    version="0.5.0",
    description="Dịch vụ nội bộ trả về số đo khuôn mặt và giải tối ưu lịch/phân công (OR-Tools)",
)


class RegistrationInput(BaseModel):
    registration_id: int
    student_id: int
    subject_id: int


class ShiftInput(BaseModel):
    shift_id: int
    subject_id: int
    exam_date: str
    start_minute: int
    end_minute: int


class RoomInput(BaseModel):
    room_id: int
    room_code: str
    capacity: int
    required_proctors: int = 2


class BusyInterval(BaseModel):
    student_id: int
    exam_date: str
    start_minute: int
    end_minute: int


class RoomOccupancy(BaseModel):
    shift_id: int
    room_id: int
    used_seats: int


class ProctorInput(BaseModel):
    proctor_id: int
    max_shifts_per_day: int = 2


class ExistingProctorAssign(BaseModel):
    proctor_id: int
    shift_id: int
    room_id: int | None = None
    exam_date: str
    start_minute: int
    end_minute: int


class ScheduleSolveRequest(BaseModel):
    registrations: list[RegistrationInput]
    shifts: list[ShiftInput]
    rooms: list[RoomInput]
    existing_student_busy: list[BusyInterval] = []
    existing_room_occupancy: list[RoomOccupancy] = []
    proctors: list[ProctorInput] = []
    existing_proctor_assignments: list[ExistingProctorAssign] = []
    max_time_seconds: float = 10.0


def verify_internal_token(x_internal_token: str | None = Header(default=None)) -> None:
    if INTERNAL_TOKEN and (
        x_internal_token is None
        or not hmac.compare_digest(x_internal_token, INTERNAL_TOKEN)
    ):
        raise HTTPException(
            status_code=status.HTTP_401_UNAUTHORIZED,
            detail="Invalid internal token",
        )


async def _read_non_empty(file: UploadFile) -> bytes:
    raw_bytes = await file.read(MAX_UPLOAD_BYTES + 1)
    if not raw_bytes:
        raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail="Empty file")
    if len(raw_bytes) > MAX_UPLOAD_BYTES:
        raise HTTPException(
            status_code=status.HTTP_413_REQUEST_ENTITY_TOO_LARGE,
            detail="File exceeds 10MB limit",
        )
    return raw_bytes


def _intervals_overlap(date1: str, s1: int, e1: int, date2: str, s2: int, e2: int) -> bool:
    return date1 == date2 and s1 < e2 and s2 < e1


def solve_schedule_cpsat(req: ScheduleSolveRequest) -> dict:
    """Giải bài toán xếp phòng-ca cho sinh viên và phân công giám thị bằng OR-Tools CP-SAT."""
    t0 = time.perf_counter()
    model = cp_model.CpModel()

    shift_by_id = {s.shift_id: s for s in req.shifts}
    room_by_id = {r.room_id: r for r in req.rooms}
    proctor_by_id = {p.proctor_id: p for p in req.proctors}

    occ_map: dict[tuple[int, int], int] = {
        (o.shift_id, o.room_id): o.used_seats for o in req.existing_room_occupancy
    }
    existing_p_by_sr: dict[tuple[int, int], set[int]] = defaultdict(set)
    existing_p_intervals: dict[int, list[ExistingProctorAssign]] = defaultdict(list)
    existing_p_day_count: dict[tuple[int, str], int] = defaultdict(int)

    for pa in req.existing_proctor_assignments:
        if pa.room_id is not None:
            existing_p_by_sr[(pa.shift_id, pa.room_id)].add(pa.proctor_id)
        existing_p_intervals[pa.proctor_id].append(pa)
        existing_p_day_count[(pa.proctor_id, pa.exam_date)] += 1

    busy_by_student: dict[int, list[BusyInterval]] = defaultdict(list)
    for b in req.existing_student_busy:
        busy_by_student[b.student_id].append(b)

    # 1. Biến phân bổ sinh viên x[(reg_id, shift_id, room_id)]
    x_vars: dict[tuple[int, int, int], cp_model.IntVar] = {}
    reg_candidates: dict[int, list[tuple[int, int, cp_model.IntVar]]] = defaultdict(list)
    sr_student_vars: dict[tuple[int, int], list[cp_model.IntVar]] = defaultdict(list)
    student_shift_vars: dict[tuple[int, int], list[cp_model.IntVar]] = defaultdict(list)

    for reg in req.registrations:
        for sh in req.shifts:
            if sh.subject_id != reg.subject_id:
                continue
            if any(_intervals_overlap(sh.exam_date, sh.start_minute, sh.end_minute, b.exam_date, b.start_minute, b.end_minute)
                   for b in busy_by_student[reg.student_id]):
                continue
            for rm in req.rooms:
                if occ_map.get((sh.shift_id, rm.room_id), 0) >= rm.capacity:
                    continue
                var = model.new_bool_var(f"x_{reg.registration_id}_{sh.shift_id}_{rm.room_id}")
                x_vars[(reg.registration_id, sh.shift_id, rm.room_id)] = var
                reg_candidates[reg.registration_id].append((sh.shift_id, rm.room_id, var))
                sr_student_vars[(sh.shift_id, rm.room_id)].append(var)
                student_shift_vars[(reg.student_id, sh.shift_id)].append(var)

    # Mỗi đăng ký thi tối đa 1 (ca, phòng)
    for reg in req.registrations:
        cands = [v for _, _, v in reg_candidates[reg.registration_id]]
        if cands:
            model.add(sum(cands) <= 1)

    # Không trùng lịch thi của cùng sinh viên giữa các ca giao nhau
    shifts_list = req.shifts
    student_ids = {r.student_id for r in req.registrations}
    for sid in student_ids:
        for i in range(len(shifts_list)):
            s1 = shifts_list[i]
            v1 = student_shift_vars.get((sid, s1.shift_id), [])
            if not v1:
                continue
            # Cùng một ca cũng không được gán quá 1 lần cho cùng SV
            model.add(sum(v1) <= 1)
            for j in range(i + 1, len(shifts_list)):
                s2 = shifts_list[j]
                if _intervals_overlap(s1.exam_date, s1.start_minute, s1.end_minute, s2.exam_date, s2.start_minute, s2.end_minute):
                    v2 = student_shift_vars.get((sid, s2.shift_id), [])
                    if v2:
                        model.add(sum(v1) + sum(v2) <= 1)

    # 2. Biến mở phòng room_used[(shift_id, room_id)] và sức chứa phòng
    room_used: dict[tuple[int, int], cp_model.IntVar] = {}
    for sh in req.shifts:
        for rm in req.rooms:
            key = (sh.shift_id, rm.room_id)
            used_before = occ_map.get(key, 0)
            vars_in_sr = sr_student_vars.get(key, [])
            if not vars_in_sr and used_before == 0:
                continue
            ru = model.new_bool_var(f"ru_{sh.shift_id}_{rm.room_id}")
            room_used[key] = ru
            if used_before > 0:
                model.add(ru == 1)
            if vars_in_sr:
                model.add(sum(vars_in_sr) + used_before <= rm.capacity * ru)

    # 3. Biến phân công giám thị p_assign[(proctor_id, shift_id, room_id)]
    p_vars: dict[tuple[int, int, int], cp_model.IntVar] = {}
    proctor_shift_vars: dict[tuple[int, int], list[cp_model.IntVar]] = defaultdict(list)
    proctor_day_vars: dict[tuple[int, str], list[cp_model.IntVar]] = defaultdict(list)
    sr_proctor_vars: dict[tuple[int, int], list[cp_model.IntVar]] = defaultdict(list)

    for (sh_id, rm_id), ru in room_used.items():
        sh = shift_by_id[sh_id]
        for p in req.proctors:
            # Kiểm tra trùng giờ với ca đã phân công trước đó của giám thị
            if any(_intervals_overlap(sh.exam_date, sh.start_minute, sh.end_minute, ep.exam_date, ep.start_minute, ep.end_minute)
                   for ep in existing_p_intervals[p.proctor_id]):
                continue
            pv = model.new_bool_var(f"p_{p.proctor_id}_{sh_id}_{rm_id}")
            p_vars[(p.proctor_id, sh_id, rm_id)] = pv
            model.add(pv <= ru)
            proctor_shift_vars[(p.proctor_id, sh_id)].append(pv)
            proctor_day_vars[(p.proctor_id, sh.exam_date)].append(pv)
            sr_proctor_vars[(sh_id, rm_id)].append(pv)

        # Không phân vượt quá số giám thị còn thiếu cho mỗi phòng-ca
        rm = room_by_id[rm_id]
        already_assigned = len(existing_p_by_sr.get((sh_id, rm_id), set()))
        remain_needed = max(0, rm.required_proctors - already_assigned)
        if sr_proctor_vars[(sh_id, rm_id)]:
            model.add(sum(sr_proctor_vars[(sh_id, rm_id)]) <= remain_needed)

    # Giám thị không coi trùng hai phòng cùng thời gian & không vượt max_shifts_per_day
    for p in req.proctors:
        for i in range(len(shifts_list)):
            s1 = shifts_list[i]
            v1 = proctor_shift_vars.get((p.proctor_id, s1.shift_id), [])
            if not v1:
                continue
            model.add(sum(v1) <= 1)
            for j in range(i + 1, len(shifts_list)):
                s2 = shifts_list[j]
                if _intervals_overlap(s1.exam_date, s1.start_minute, s1.end_minute, s2.exam_date, s2.start_minute, s2.end_minute):
                    v2 = proctor_shift_vars.get((p.proctor_id, s2.shift_id), [])
                    if v2:
                        model.add(sum(v1) + sum(v2) <= 1)

        dates = {s.exam_date for s in shifts_list}
        for d in dates:
            dv = proctor_day_vars.get((p.proctor_id, d), [])
            if dv:
                remain = max(0, p.max_shifts_per_day - existing_p_day_count.get((p.proctor_id, d), 0))
                model.add(sum(dv) <= remain)

    # Cân bằng tải giữa các giám thị
    max_total_proctor_load = model.new_int_var(0, max(1, len(room_used) + 10), "max_p_load")
    for p in req.proctors:
        all_p_vars = [v for (pid, _, _), v in p_vars.items() if pid == p.proctor_id]
        base_load = len(existing_p_intervals[p.proctor_id])
        if all_p_vars:
            model.add(sum(all_p_vars) + base_load <= max_total_proctor_load)

    # Hàm mục tiêu: ưu tiên xếp đủ thí sinh (+1000), lấp đủ giám thị (+300), gom gọn số phòng (-20), chia đều giám thị (-2)
    obj_terms = []
    for var in x_vars.values():
        obj_terms.append(1000 * var)
    for pv in p_vars.values():
        obj_terms.append(300 * pv)
    for ru in room_used.values():
        obj_terms.append(-20 * ru)
    obj_terms.append(-2 * max_total_proctor_load)
    model.maximize(sum(obj_terms))

    solver = cp_model.CpSolver()
    solver.parameters.max_time_in_seconds = max(1.0, min(30.0, req.max_time_seconds))
    status_code = solver.solve(model)
    status_name = solver.status_name(status_code)

    ticket_assignments = []
    assigned_reg_ids = set()
    proctor_assignments = []
    understaffed_rooms = []

    if status_code in (cp_model.OPTIMAL, cp_model.FEASIBLE):
        for (reg_id, sh_id, rm_id), var in x_vars.items():
            if solver.value(var) == 1:
                assigned_reg_ids.add(reg_id)
                ticket_assignments.append({
                    "registration_id": reg_id,
                    "shift_id": sh_id,
                    "room_id": rm_id,
                })

        for (sh_id, rm_id), ru in room_used.items():
            if solver.value(ru) == 1:
                assigned_here = [
                    pid for (pid, s_id, r_id), pv in p_vars.items()
                    if s_id == sh_id and r_id == rm_id and solver.value(pv) == 1
                ]
                for idx, pid in enumerate(assigned_here):
                    proctor_assignments.append({
                        "proctor_id": pid,
                        "shift_id": sh_id,
                        "room_id": rm_id,
                        "role_in_room": "CHIEF" if idx == 0 else "ASSISTANT",
                    })
                req_cnt = room_by_id[rm_id].required_proctors
                already_cnt = len(existing_p_by_sr.get((sh_id, rm_id), set()))
                if len(assigned_here) + already_cnt < req_cnt:
                    understaffed_rooms.append({
                        "shift_id": sh_id,
                        "room_id": rm_id,
                        "assigned": len(assigned_here) + already_cnt,
                        "required": req_cnt,
                    })

    unassigned_reg_ids = [r.registration_id for r in req.registrations if r.registration_id not in assigned_reg_ids]
    return {
        "status": status_name,
        "solve_time_ms": int((time.perf_counter() - t0) * 1000),
        "ticket_assignments": ticket_assignments,
        "unassigned_registration_ids": unassigned_reg_ids,
        "proctor_assignments": proctor_assignments,
        "understaffed_rooms": understaffed_rooms,
    }


@app.get("/health", dependencies=[Depends(verify_internal_token)])
def health() -> dict:
    return get_runtime_status()


@app.post("/face/quality", dependencies=[Depends(verify_internal_token)])
async def face_quality(
    file: UploadFile = File(...),
) -> dict:
    raw_bytes = await _read_non_empty(file)
    try:
        return measure_photo_quality(raw_bytes)
    except ValueError as exc:
        raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail=str(exc)) from exc


@app.post("/face/liveness", dependencies=[Depends(verify_internal_token)])
async def face_liveness(
    file: UploadFile = File(...),
) -> dict:
    raw_bytes = await _read_non_empty(file)
    try:
        return measure_liveness(raw_bytes)
    except ValueError as exc:
        raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail=str(exc)) from exc


@app.post("/face/extract", dependencies=[Depends(verify_internal_token)])
async def face_extract(
    file: UploadFile = File(...),
) -> dict:
    raw_bytes = await _read_non_empty(file)
    try:
        return extract_embedding(raw_bytes)
    except ValueError as exc:
        raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail=str(exc)) from exc


@app.post("/face/verify", dependencies=[Depends(verify_internal_token)])
async def face_verify(
    file: UploadFile = File(...),
    reference_embedding: str = Form(...),
) -> dict:
    raw_bytes = await _read_non_empty(file)
    try:
        parsed = json.loads(reference_embedding)
        if not isinstance(parsed, list):
            raise ValueError("reference_embedding phải là mảng JSON số thực.")
        ref_vec = [float(x) for x in parsed]
        return verify_face_1_to_1(raw_bytes, ref_vec)
    except (ValueError, TypeError, json.JSONDecodeError) as exc:
        raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail=str(exc)) from exc


@app.post("/schedule/solve", dependencies=[Depends(verify_internal_token)])
def schedule_solve(
    body: ScheduleSolveRequest,
) -> dict:
    return solve_schedule_cpsat(body)
