package com.exam.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app")
public class AppProperties {

    private final Otp otp = new Otp();
    private final Face face = new Face();
    private final Seed seed = new Seed();
    private final Storage storage = new Storage();
    private final Crypto crypto = new Crypto();
    private final Privacy privacy = new Privacy();
    private final FaceMatch faceMatch = new FaceMatch();
    private final Ticket ticket = new Ticket();

    public Otp getOtp() {
        return otp;
    }

    public Face getFace() {
        return face;
    }

    public Seed getSeed() {
        return seed;
    }

    public Storage getStorage() {
        return storage;
    }

    public Crypto getCrypto() {
        return crypto;
    }

    public Privacy getPrivacy() {
        return privacy;
    }

    public FaceMatch getFaceMatch() {
        return faceMatch;
    }

    public Ticket getTicket() {
        return ticket;
    }

    public static class Otp {
        private int ttlSeconds = 300;
        private int maxAttempts = 5;
        private int maxLoginFailures = 5;
        private int lockMinutes = 15;
        private boolean devDisplay = true;

        public int getTtlSeconds() {
            return ttlSeconds;
        }

        public void setTtlSeconds(int ttlSeconds) {
            this.ttlSeconds = ttlSeconds;
        }

        public int getMaxAttempts() {
            return maxAttempts;
        }

        public void setMaxAttempts(int maxAttempts) {
            this.maxAttempts = maxAttempts;
        }

        public int getMaxLoginFailures() {
            return maxLoginFailures;
        }

        public void setMaxLoginFailures(int maxLoginFailures) {
            this.maxLoginFailures = maxLoginFailures;
        }

        public int getLockMinutes() {
            return lockMinutes;
        }

        public void setLockMinutes(int lockMinutes) {
            this.lockMinutes = lockMinutes;
        }

        public boolean isDevDisplay() {
            return devDisplay;
        }

        public void setDevDisplay(boolean devDisplay) {
            this.devDisplay = devDisplay;
        }
    }

    public static class Face {
        private String baseUrl = "http://localhost:8000";
        private String internalToken = "dev-internal-token-change-me";
        private int timeoutMs = 3000;

        public String getBaseUrl() {
            return baseUrl;
        }

        public void setBaseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
        }

        public String getInternalToken() {
            return internalToken;
        }

        public void setInternalToken(String internalToken) {
            this.internalToken = internalToken;
        }

        public int getTimeoutMs() {
            return timeoutMs;
        }

        public void setTimeoutMs(int timeoutMs) {
            this.timeoutMs = timeoutMs;
        }
    }

    public static class Seed {
        private boolean enabled = true;
        private boolean demoExam = false;
        private String defaultStudentPassword = "Student@123";
        private String defaultProctorPassword = "Proctor@123";

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public boolean isDemoExam() {
            return demoExam;
        }

        public void setDemoExam(boolean demoExam) {
            this.demoExam = demoExam;
        }

        public String getDefaultStudentPassword() {
            return defaultStudentPassword;
        }

        public void setDefaultStudentPassword(String defaultStudentPassword) {
            this.defaultStudentPassword = defaultStudentPassword;
        }

        public String getDefaultProctorPassword() {
            return defaultProctorPassword;
        }

        public void setDefaultProctorPassword(String defaultProctorPassword) {
            this.defaultProctorPassword = defaultProctorPassword;
        }
    }

    public static class Storage {
        private String faceDir = "./data/faces";

        public String getFaceDir() {
            return faceDir;
        }

        public void setFaceDir(String faceDir) {
            this.faceDir = faceDir;
        }
    }

    public static class Crypto {
        private String aesKeyBase64 = "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=";
        private String keyVersion = "v1";

        public String getAesKeyBase64() {
            return aesKeyBase64;
        }

        public void setAesKeyBase64(String aesKeyBase64) {
            this.aesKeyBase64 = aesKeyBase64;
        }

        public String getKeyVersion() {
            return keyVersion;
        }

        public void setKeyVersion(String keyVersion) {
            this.keyVersion = keyVersion;
        }
    }

    public static class Privacy {
        private String consentVersion = "v1.0";
        private int defaultRetentionDays = 180;
        private int maxRetentionDays = 365;

        public String getConsentVersion() {
            return consentVersion;
        }

        public void setConsentVersion(String consentVersion) {
            this.consentVersion = consentVersion;
        }

        public int getDefaultRetentionDays() {
            return defaultRetentionDays;
        }

        public void setDefaultRetentionDays(int defaultRetentionDays) {
            this.defaultRetentionDays = defaultRetentionDays;
        }

        public int getMaxRetentionDays() {
            return maxRetentionDays;
        }

        public void setMaxRetentionDays(int maxRetentionDays) {
            this.maxRetentionDays = maxRetentionDays;
        }
    }

    public static class FaceMatch {
        private double thresholdGreen = 0.42;
        private double thresholdYellow = 0.32;
        private double thresholdLiveness = 0.50;
        private boolean requireLiveness = false;
        private double minPhotoQuality = 0.50;

        public double getThresholdGreen() {
            return thresholdGreen;
        }

        public void setThresholdGreen(double thresholdGreen) {
            this.thresholdGreen = thresholdGreen;
        }

        public double getThresholdYellow() {
            return thresholdYellow;
        }

        public void setThresholdYellow(double thresholdYellow) {
            this.thresholdYellow = thresholdYellow;
        }

        public double getThresholdLiveness() {
            return thresholdLiveness;
        }

        public void setThresholdLiveness(double thresholdLiveness) {
            this.thresholdLiveness = thresholdLiveness;
        }

        public boolean isRequireLiveness() {
            return requireLiveness;
        }

        public void setRequireLiveness(boolean requireLiveness) {
            this.requireLiveness = requireLiveness;
        }

        public double getMinPhotoQuality() {
            return minPhotoQuality;
        }

        public void setMinPhotoQuality(double minPhotoQuality) {
            this.minPhotoQuality = minPhotoQuality;
        }
    }

    public static class Ticket {
        private String hmacSecret = "dev-ticket-hmac-secret-change-in-prod-32bytes";
        private String keyVersion = "k1";
        private String zoneId = "Asia/Ho_Chi_Minh";
        private int scanSessionSeconds = 60;

        public String getHmacSecret() {
            return hmacSecret;
        }

        public void setHmacSecret(String hmacSecret) {
            this.hmacSecret = hmacSecret;
        }

        public String getKeyVersion() {
            return keyVersion;
        }

        public void setKeyVersion(String keyVersion) {
            this.keyVersion = keyVersion;
        }

        public String getZoneId() {
            return zoneId;
        }

        public void setZoneId(String zoneId) {
            this.zoneId = zoneId;
        }

        public int getScanSessionSeconds() {
            return scanSessionSeconds;
        }

        public void setScanSessionSeconds(int scanSessionSeconds) {
            this.scanSessionSeconds = scanSessionSeconds;
        }
    }
}
