package com.exam.controller;

import com.exam.model.User;
import com.exam.service.AuthService;
import com.exam.service.NotificationService;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
@RequestMapping("/notifications")
public class NotificationController {

    private final AuthService authService;
    private final NotificationService notificationService;

    public NotificationController(AuthService authService,
                                  NotificationService notificationService) {
        this.authService = authService;
        this.notificationService = notificationService;
    }

    @GetMapping
    public String notificationsPage(Authentication authentication, Model model) {
        User currentUser = authService.findByUsernameOrThrow(authentication.getName());
        model.addAttribute("currentUser", currentUser);
        model.addAttribute("notifications", notificationService.listForUser(currentUser.getId()));
        model.addAttribute("unreadNotifications", notificationService.countUnread(currentUser.getId()));
        return "notifications";
    }

    @PostMapping("/{id}/read")
    public String markRead(@PathVariable Long id,
                           Authentication authentication,
                           RedirectAttributes ra) {
        User currentUser = authService.findByUsernameOrThrow(authentication.getName());
        try {
            notificationService.markRead(id, currentUser);
        } catch (RuntimeException ex) {
            ra.addFlashAttribute("errorMsg", ex.getMessage());
        }
        return "redirect:/notifications";
    }

    @PostMapping("/read-all")
    public String markAllRead(Authentication authentication, RedirectAttributes ra) {
        User currentUser = authService.findByUsernameOrThrow(authentication.getName());
        int count = notificationService.markAllRead(currentUser);
        ra.addFlashAttribute("successMsg", count > 0
                ? "Đã đánh dấu đã đọc " + count + " thông báo."
                : "Không có thông báo chưa đọc.");
        return "redirect:/notifications";
    }
}
