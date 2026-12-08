package app.replydraft.ime;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.IOException;
import java.net.URISyntaxException;
import java.security.GeneralSecurityException;
import org.json.JSONException;

public final class SettingsActivity extends Activity {
    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        LocalSettings settings = new LocalSettings(this);
        LocalSettings.Configuration config = settings.configuration();
        ScrollView screen = new ScrollView(this);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(24 * getResources().getDisplayMetrics().density);
        layout.setPadding(padding, padding * 2, padding, padding * 2);
        screen.addView(layout);
        setContentView(screen);

        TextView title = new TextView(this);
        title.setText(R.string.app_name);
        title.setTextSize(26);
        title.setTypeface(null, Typeface.BOLD);
        layout.addView(title);

        TextView intro = new TextView(this);
        intro.setText(R.string.settings_intro);
        intro.setTextSize(16);
        intro.setPadding(0, padding / 2, 0, padding / 2);
        layout.addView(intro);

        EditText apiBase = field(layout, R.string.api_address);
        apiBase.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        apiBase.setText(config.apiBase);
        EditText model = field(layout, R.string.model_id);
        model.setText(config.model);
        EditText key = field(layout, keyHint(config));
        key.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        key.setSaveEnabled(false);
        key.setImportantForAutofill(EditText.IMPORTANT_FOR_AUTOFILL_NO);
        TextView status = new TextView(this);

        button(layout, R.string.save_settings, () -> {
            String modelId = model.getText().toString().trim();
            String apiKey = key.getText().toString().trim();
            String endpoint;
            try {
                endpoint = OpenAiTutor.normalizeBase(apiBase.getText().toString());
            } catch (URISyntaxException error) {
                status.setText(R.string.invalid_address);
                return;
            }
            if (modelId.isEmpty() || modelId.matches(".*\\s.*")) {
                status.setText(R.string.invalid_model);
                return;
            }
            if (!apiKey.isEmpty() && !OpenAiTutor.plausibleKey(apiKey)) {
                status.setText(R.string.invalid_key);
                return;
            }
            boolean changed = !settings.configuration().apiBase.equals(endpoint);
            try {
                settings.save(endpoint, modelId, apiKey);
                apiBase.setText(endpoint);
                key.setText("");
                LocalSettings.Configuration saved = settings.configuration();
                key.setHint(keyHint(saved));
                status.setText(saved.hasKey() ? getString(R.string.saved_to, OpenAiTutor.destination(endpoint))
                    : getString(changed ? R.string.new_address_needs_key : R.string.saved_needs_key));
            } catch (GeneralSecurityException error) {
                status.setText(R.string.save_failed);
            }
        });
        button(layout, R.string.clear_key, () -> {
            try {
                settings.clearKey();
                key.setText("");
                key.setHint(R.string.api_key);
                status.setText(R.string.key_removed);
            } catch (GeneralSecurityException error) {
                status.setText(R.string.save_failed);
            }
        });
        layout.addView(status);
        Button test = new Button(this);
        test.setText(R.string.test_connection);
        test.setOnClickListener(view -> {
            LocalSettings.Configuration saved = settings.configuration();
            if (key.length() != 0 || !saved.model.equals(model.getText().toString().trim())
                    || !saved.apiBase.equals(apiBase.getText().toString().trim())) {
                status.setText(R.string.save_before_test);
                return;
            }
            if (!saved.hasKey() || saved.model.isEmpty()) {
                status.setText(R.string.need_configuration);
                return;
            }
            test.setEnabled(false);
            status.setText(getString(R.string.testing_to, OpenAiTutor.destination(saved.apiBase)));
            new Thread(() -> {
                int result = connectionResult(saved);
                runOnUiThread(() -> {
                    if (!isDestroyed()) {
                        status.setText(result);
                        test.setEnabled(true);
                    }
                });
            }, "api-connection-test").start();
        });
        layout.addView(test, -1, -2);
        button(layout, R.string.open_keyboard_settings, () ->
            startActivity(new Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)));
        button(layout, R.string.choose_keyboard, () ->
            getSystemService(InputMethodManager.class).showInputMethodPicker());
        layout.setFocusableInTouchMode(true);
        layout.requestFocus();
    }

    private static int keyHint(LocalSettings.Configuration config) {
        return config.hasKey() ? R.string.keep_key : R.string.api_key;
    }

    private static int connectionResult(LocalSettings.Configuration config) {
        try {
            OpenAiTutor.testConnection(config);
            return R.string.connection_ok;
        } catch (OpenAiTutor.Failure error) {
            return error.message;
        } catch (IOException error) {
            return OpenAiTutor.connectionError(error);
        } catch (GeneralSecurityException error) {
            return R.string.key_read_failed;
        } catch (JSONException error) {
            return R.string.incompatible_response;
        }
    }

    private EditText field(LinearLayout parent, int hint) {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setHint(hint);
        input.setContentDescription(getString(hint));
        parent.addView(input, -1, -2);
        return input;
    }

    private void button(LinearLayout parent, int title, Runnable action) {
        Button button = new Button(this);
        button.setText(title);
        button.setOnClickListener(view -> action.run());
        parent.addView(button, -1, -2);
    }
}
