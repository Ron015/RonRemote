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
 * Screen 2: Unique Username + Password Registration Activity.
 */
public class RegisterActivity extends AppCompatActivity {

    private AuthRepository authRepository;
    private EditText inputUsername;
    private EditText inputPassword;
    private EditText inputConfirm;
    private TextView txtError;
    private Button btnSubmit;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_register);
        authRepository = new AuthRepository();

        inputUsername = findViewById(R.id.input_reg_username);
        inputPassword = findViewById(R.id.input_reg_password);
        inputConfirm = findViewById(R.id.input_reg_confirm);
        txtError = findViewById(R.id.txt_reg_error);
        btnSubmit = findViewById(R.id.btn_register_submit);
        Button btnBack = findViewById(R.id.btn_back_login);

        btnSubmit.setOnClickListener(v -> submitRegistration());
        btnBack.setOnClickListener(v -> finish());
    }

    private void submitRegistration() {
        txtError.setVisibility(View.GONE);
        String username = inputUsername.getText().toString();
        String password = inputPassword.getText().toString();
        String confirm = inputConfirm.getText().toString();

        if (!password.equals(confirm)) {
            txtError.setText("Passwords do not match.");
            txtError.setVisibility(View.VISIBLE);
            return;
        }

        btnSubmit.setEnabled(false);
        authRepository.register(username, password, new AuthRepository.AuthCallback() {
            @Override
            public void onSuccess(UserProfile profile) {
                runOnUiThread(() -> {
                    Intent intent = new Intent(RegisterActivity.this, DashboardActivity.class);
                    intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
                    startActivity(intent);
                    finish();
                });
            }

            @Override
            public void onError(String message) {
                runOnUiThread(() -> {
                    btnSubmit.setEnabled(true);
                    txtError.setText(message);
                    txtError.setVisibility(View.VISIBLE);
                });
            }
        });
    }
}
