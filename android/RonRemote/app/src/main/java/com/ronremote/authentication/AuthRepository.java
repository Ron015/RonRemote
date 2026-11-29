package com.ronremote.authentication;

import androidx.annotation.NonNull;

import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.database.DataSnapshot;
import com.google.firebase.database.DatabaseError;
import com.google.firebase.database.DatabaseReference;
import com.google.firebase.database.FirebaseDatabase;
import com.google.firebase.database.ValueEventListener;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Username + Password authentication repository backed by Firebase Authentication
 * and atomic unique-username reservations in Firebase Realtime Database.
 */
public class AuthRepository {

    private static final String USERNAME_DOMAIN = "@users.ronremote.app";
    private static final Pattern USERNAME_PATTERN = Pattern.compile("^[a-z0-9_]{3,24}$");

    private final FirebaseAuth firebaseAuth;
    private final DatabaseReference rootRef;

    public interface AuthCallback {
        void onSuccess(UserProfile profile);
        void onError(String message);
    }

    public AuthRepository() {
        this.firebaseAuth = FirebaseAuth.getInstance();
        this.rootRef = FirebaseDatabase.getInstance().getReference();
    }

    public static String normalizeUsername(String raw) {
        return raw == null ? "" : raw.trim().toLowerCase(Locale.US);
    }

    public static String validateCredentials(String rawUsername, String password) {
        String username = normalizeUsername(rawUsername);
        if (!USERNAME_PATTERN.matcher(username).matches()) {
            return "Username must be 3-24 lowercase letters, numbers, or underscores.";
        }
        if (password == null || password.length() < 8) {
            return "Password must be at least 8 characters.";
        }
        return null;
    }

    public FirebaseUser getCurrentUser() {
        return firebaseAuth.getCurrentUser();
    }

    public boolean isAuthenticated() {
        return firebaseAuth.getCurrentUser() != null;
    }

    public void register(String rawUsername, String password, AuthCallback callback) {
        String validationError = validateCredentials(rawUsername, password);
        if (validationError != null) {
            callback.onError(validationError);
            return;
        }
        final String username = normalizeUsername(rawUsername);
        final String syntheticEmail = username + USERNAME_DOMAIN;

        firebaseAuth.createUserWithEmailAndPassword(syntheticEmail, password)
                .addOnSuccessListener(authResult -> {
                    FirebaseUser user = authResult.getUser();
                    if (user == null) {
                        callback.onError("Account created but user session unavailable.");
                        return;
                    }
                    final String uid = user.getUid();
                    DatabaseReference usernameRef = rootRef.child("usernames").child(username);
                    usernameRef.setValue(uid).addOnSuccessListener(unused -> {
                        UserProfile profile = new UserProfile(uid, username, System.currentTimeMillis());
                        rootRef.child("users").child(uid).child("profile").setValue(profile)
                                .addOnSuccessListener(v -> callback.onSuccess(profile))
                                .addOnFailureListener(err -> callback.onError("Profile save failed: " + err.getMessage()));
                    }).addOnFailureListener(err -> {
                        // Username was already taken; roll back newly created auth user
                        user.delete();
                        callback.onError("Username is already registered. Choose another username.");
                    });
                })
                .addOnFailureListener(err -> callback.onError(
                        err.getMessage() != null ? err.getMessage() : "Registration failed."
                ));
    }

    public void login(String rawUsername, String password, AuthCallback callback) {
        String validationError = validateCredentials(rawUsername, password);
        if (validationError != null) {
            callback.onError(validationError);
            return;
        }
        final String username = normalizeUsername(rawUsername);
        final String syntheticEmail = username + USERNAME_DOMAIN;

        firebaseAuth.signInWithEmailAndPassword(syntheticEmail, password)
                .addOnSuccessListener(authResult -> {
                    FirebaseUser user = authResult.getUser();
                    if (user == null) {
                        callback.onError("Authentication failed.");
                        return;
                    }
                    rootRef.child("users").child(user.getUid()).child("profile")
                            .addListenerForSingleValueEvent(new ValueEventListener() {
                                @Override
                                public void onDataChange(@NonNull DataSnapshot snapshot) {
                                    UserProfile profile = snapshot.getValue(UserProfile.class);
                                    if (profile == null) {
                                        profile = new UserProfile(user.getUid(), username, System.currentTimeMillis());
                                    }
                                    callback.onSuccess(profile);
                                }

                                @Override
                                public void onCancelled(@NonNull DatabaseError error) {
                                    callback.onError(error.getMessage());
                                }
                            });
                })
                .addOnFailureListener(err -> callback.onError("Invalid username or password."));
    }

    public void signOut() {
        firebaseAuth.signOut();
    }
}
