package com.ronremote.authentication;

/**
 * Authenticated RonRemote user profile model persisted in Firebase Realtime Database.
 */
public class UserProfile {
    public String uid;
    public String username;
    public long createdAt;

    public UserProfile() {
        // Default constructor required by Firebase Realtime Database
    }

    public UserProfile(String uid, String username, long createdAt) {
        this.uid = uid;
        this.username = username;
        this.createdAt = createdAt;
    }
}
