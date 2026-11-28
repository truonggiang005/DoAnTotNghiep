package com.exam.model;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "proctor_assignments", uniqueConstraints = {
        @UniqueConstraint(name = "uk_room_session_proctor", columnNames = {"room_session_id", "proctor_id"})
})
public class ProctorAssignment {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.EAGER, optional = false)
    @JoinColumn(name = "room_session_id", nullable = false)
    private ExamRoomSession roomSession;

    @ManyToOne(fetch = FetchType.EAGER, optional = false)
    @JoinColumn(name = "proctor_id", nullable = false)
    private Proctor proctor;

    @Enumerated(EnumType.STRING)
    @Column(name = "role_in_room", nullable = false, length = 20)
    private ProctorRoleInRoom roleInRoom = ProctorRoleInRoom.CHIEF;

    @Enumerated(EnumType.STRING)
    @Column(name = "assignment_source", nullable = false, length = 20)
    private AssignmentSource assignmentSource = AssignmentSource.MANUAL;

    @Enumerated(EnumType.STRING)
    @Column(name = "checkin_status", nullable = false, length = 20)
    private ProctorCheckinStatus checkinStatus = ProctorCheckinStatus.ASSIGNED;

    @Column(name = "checked_in_at")
    private Instant checkedInAt;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "replaced_by_proctor_id")
    private Proctor replacedByProctor;

    @Column(length = 300)
    private String note;

    public Long getId() {
        return id;
    }

    public ExamRoomSession getRoomSession() {
        return roomSession;
    }

    public void setRoomSession(ExamRoomSession roomSession) {
        this.roomSession = roomSession;
    }

    public Proctor getProctor() {
        return proctor;
    }

    public void setProctor(Proctor proctor) {
        this.proctor = proctor;
    }

    public ProctorRoleInRoom getRoleInRoom() {
        return roleInRoom;
    }

    public void setRoleInRoom(ProctorRoleInRoom roleInRoom) {
        this.roleInRoom = roleInRoom;
    }

    public AssignmentSource getAssignmentSource() {
        return assignmentSource;
    }

    public void setAssignmentSource(AssignmentSource assignmentSource) {
        this.assignmentSource = assignmentSource;
    }

    public ProctorCheckinStatus getCheckinStatus() {
        return checkinStatus;
    }

    public void setCheckinStatus(ProctorCheckinStatus checkinStatus) {
        this.checkinStatus = checkinStatus;
    }

    public Instant getCheckedInAt() {
        return checkedInAt;
    }

    public void setCheckedInAt(Instant checkedInAt) {
        this.checkedInAt = checkedInAt;
    }

    public Proctor getReplacedByProctor() {
        return replacedByProctor;
    }

    public void setReplacedByProctor(Proctor replacedByProctor) {
        this.replacedByProctor = replacedByProctor;
    }

    public String getNote() {
        return note;
    }

    public void setNote(String note) {
        this.note = note;
    }
}
