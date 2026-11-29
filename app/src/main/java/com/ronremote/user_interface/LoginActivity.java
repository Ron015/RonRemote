package com.ronremote.user_interface;

import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.ronremote.R;
import com.ronremote.authentication.AuthRepository;
import com.ronremote.authentication.UserProfile;

/**
 * Screen 1: Username + Password Login Activity.
 */
public class LoginActivity extends AppCompatActivity {

    private AuthRepository authRepository;
    private EditText inputUsername;
    private EditText inputPassword;
    private TextView txtError;
    private Button btnLogin;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        authRepository = new AuthRepository();
        if (authRepository.isAuthenticated()) {
            openDashboard();
            return;
        }
        setContentView(R.layout.activity_login);

        inputUsername = findViewById(R.id.input_username);
        inputPassword = findViewById(R.id.input_password);
        txtError = findViewById(R.id.txt_login_error);
        btnLogin = findViewById(R.id.btn_login);
        Button btnGoRegister = findViewById(R.id.btn_go_register);

        btnLogin.setOnClickListener(v -> submitLogin());
        btnGoRegister.setOnClickListener(v ->
                startActivity(new Intent(LoginActivity.this, RegisterActivity.class)));
    }

    private void submitLogin() {
        txtError.setVisibility(View.GONE);
        String username = inputUsername.getText().toString();
        String password = inputPassword.getText().toString();
        btnLogin.setEnabled(false);

        authRepository.login(username, password, new AuthRepository.AuthCallback() {
            @Override
            public void onSuccess(UserProfile profile) {
                runOnUiThread(() -> openDashboard());
            }

            @Override
            public void onError(String message) {
                runOnUiThread(() -> {
                    btnLogin.setEnabled(true);
                    txtError.setText(message);
                    txtError.setVisibility(View.VISIBLE);
                });
            }
        });
    }

    private void openDashboard() {
        Intent intent = new Intent(this, DashboardActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        startActivity(intent);
        finish();
    }
}
