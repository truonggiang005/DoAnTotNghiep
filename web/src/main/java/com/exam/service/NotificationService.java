package com.exam.service;

import com.exam.model.Notification;
import com.exam.model.NotificationChannel;
import com.exam.model.NotificationStatus;
import com.exam.model.Role;
import com.exam.model.User;
import com.exam.model.UserStatus;
import com.exam.repository.NotificationRepository;
import com.exam.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Service
public class NotificationService {

    private static final Logger log = LoggerFactory.getLogger(NotificationService.class);

    private final NotificationRepository notificationRepository;
    private final UserRepository userRepository;

    public NotificationService(NotificationRepository notificationRepository,
                               UserRepository userRepository) {
        this.notificationRepository = notificationRepository;
        this.userRepository = userRepository;
    }

    @Transactional
    public Notification notifyUser(User recipient, String title, String content) {
        if (recipient == null) {
            return null;
        }
        String safeTitle = title == null ? "Thông báo hệ thống" : title.trim();
        if (safeTitle.length() > 200) {
            safeTitle = safeTitle.substring(0, 197) + "...";
        }
        String safeContent = (content == null || content.isBlank()) ? safeTitle : content.trim();

        Notification notification = new Notification();
        notification.setRecipient(recipient);
        notification.setChannel(NotificationChannel.IN_APP);
        notification.setTitle(safeTitle);
        notification.setContent(safeContent);
        notification.setStatus(NotificationStatus.SENT);
        notification.setSentAt(Instant.now());
        Notification saved = notificationRepository.save(notification);

        log.info("[NOTIFICATION][IN_APP] to={} ({}): {}", recipient.getUsername(), recipient.getEmail(), safeTitle);
        return saved;
    }

    @Transactional
    public void notifyUsers(Collection<User> recipients, String title, String content) {
        if (recipients == null || recipients.isEmpty()) {
            return;
        }
        Set<Long> seenIds = new HashSet<>();
        for (User user : recipients) {
            if (user != null && user.getId() != null && seenIds.add(user.getId())) {
                notifyUser(user, title, content);
            }
        }
    }

    @Transactional
    public void notifyStaff(String title, String content) {
        List<User> staffUsers = userRepository.findByRoleAndStatus(Role.STAFF, UserStatus.ACTIVE);
        notifyUsers(staffUsers, title, content);
    }

    @Transactional(readOnly = true)
    public List<Notification> listForUser(Long userId) {
        return notificationRepository.findTop50ByRecipientIdOrderByCreatedAtDesc(userId);
    }

    @Transactional(readOnly = true)
    public long countUnread(Long userId) {
        return notificationRepository.countByRecipientIdAndReadAtIsNull(userId);
    }

    @Transactional
    public void markRead(Long notificationId, User currentUser) {
        Notification notification = notificationRepository.findById(notificationId)
                .orElseThrow(() -> new IllegalArgumentException("Không tìm thấy thông báo #" + notificationId));
        if (!notification.getRecipient().getId().equals(currentUser.getId())) {
            throw new SecurityException("Bạn không có quyền cập nhật thông báo này.");
        }
        if (notification.getReadAt() == null) {
            notification.setReadAt(Instant.now());
            notification.setStatus(NotificationStatus.READ);
            notificationRepository.save(notification);
        }
    }

    @Transactional
    public int markAllRead(User currentUser) {
        List<Notification> notifications = notificationRepository.findTop50ByRecipientIdOrderByCreatedAtDesc(currentUser.getId());
        Instant now = Instant.now();
        int updated = 0;
        for (Notification n : notifications) {
            if (n.getReadAt() == null) {
                n.setReadAt(now);
                n.setStatus(NotificationStatus.READ);
                notificationRepository.save(n);
                updated++;
            }
        }
        return updated;
    }
}
