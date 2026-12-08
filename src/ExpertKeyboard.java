package app.replydraft.ime;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.inputmethodservice.InputMethodService;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.IOException;
import java.io.InputStream;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.json.JSONException;

public final class ExpertKeyboard extends InputMethodService {
    private final QuestionDraft draft = new QuestionDraft();
    private final Handler mainThread = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private int session;
    private Future<?> pending;
    private Button generate;
    private Button addClipboard;
    private Button clear;
    private TextView status;
    private TextView destination;
    private LinearLayout actions;
    private LinearLayout contextRows;
    private ScrollView context;
    private LinearLayout target;

    @Override
    public View onCreateInputView() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(8), dp(8), dp(8), dp(8));
        panel.setOnApplyWindowInsetsListener((view, insets) -> {
            int bottom = Build.VERSION.SDK_INT >= 30
                ? insets.getInsets(WindowInsets.Type.navigationBars()).bottom
                : insets.getSystemWindowInsetBottom();
            view.setPadding(dp(8), dp(8), dp(8), dp(8) + bottom);
            return insets;
        });

        status = new TextView(this);
        status.setTextSize(14);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setPadding(dp(4), 0, dp(4), dp(4));
        panel.addView(status, -1, -2);

        target = new LinearLayout(this);
        target.setOrientation(LinearLayout.VERTICAL);
        panel.addView(target, -1, -2);

        context = new ScrollView(this);
        context.setFillViewport(true);
        contextRows = new LinearLayout(this);
        contextRows.setOrientation(LinearLayout.VERTICAL);
        context.addView(contextRows, -1, -2);
        target.addView(context, -1, dp(140));

        actions = row(target);
        addClipboard = rowButton(actions, R.string.add_clipboard, this::addFromClipboard);
        clear = rowButton(actions, R.string.clear_context, () -> {
            draft.items().clear();
            renderContext();
            updateControls();
            status.setText(R.string.copy_hint);
        });

        destination = new TextView(this);
        destination.setTextSize(12);
        destination.setPadding(dp(4), dp(4), dp(4), 0);
        target.addView(destination, -1, -2);
        generate = button(R.string.generate_clipboard, this::generate);
        target.addView(generate, -1, -2);

        LinearLayout controls = row(panel);
        rowButton(controls, R.string.switch_back, () -> {
            if (!switchToPreviousInputMethod()) {
                getSystemService(InputMethodManager.class).showInputMethodPicker();
            }
        });
        rowButton(controls, R.string.api_settings, () -> startActivity(
            new Intent(this, SettingsActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)));

        renderContext();
        updateControls();
        return panel;
    }

    @Override
    public boolean onEvaluateFullscreenMode() {
        return false;
    }

    @Override
    public void onStartInput(EditorInfo info, boolean restarting) {
        super.onStartInput(info, restarting);
        resetSession(!restarting);
    }

    @Override
    public void onStartInputView(EditorInfo info, boolean restarting) {
        super.onStartInputView(info, restarting);
        updateControls();
    }

    @Override
    public void onFinishInputView(boolean finishingInput) {
        resetSession(true);
        super.onFinishInputView(finishingInput);
    }

    @Override
    public void onFinishInput() {
        resetSession(true);
        super.onFinishInput();
    }

    @Override
    public void onDestroy() {
        resetSession(true);
        worker.shutdownNow();
        super.onDestroy();
    }

    private void resetSession(boolean clearDraft) {
        session++;
        if (pending != null) {
            pending.cancel(true);
            pending = null;
        }
        if (clearDraft && !draft.items().isEmpty()) {
            draft.items().clear();
            renderContext();
        }
        updateControls();
    }

    private void updateControls() {
        if (status == null) {
            return;
        }
        boolean editable = canFillCurrentEditor();
        boolean hasContext = !draft.items().isEmpty();
        target.setVisibility(editable ? View.VISIBLE : View.GONE);
        context.setVisibility(hasContext ? View.VISIBLE : View.GONE);
        clear.setEnabled(hasContext && pending == null);
        addClipboard.setEnabled(pending == null && draft.items().size() < QuestionDraft.MAX_ITEMS);
        generate.setEnabled(pending == null);
        generate.setText(hasContext ? R.string.generate_context : R.string.generate_clipboard);
        LocalSettings.Configuration config = new LocalSettings(this).configuration();
        destination.setText(getString(R.string.content_sent_to, OpenAiTutor.destination(config.apiBase)));
        status.setText(editable ? (hasContext ? R.string.context_hint : R.string.copy_hint) : R.string.editor_hint);
    }

    private void addFromClipboard() {
        if (!canFillCurrentEditor() || pending != null) {
            return;
        }
        ClipData clip = currentClipboard();
        if (clip == null) {
            status.setText(R.string.empty_clipboard);
            return;
        }
        boolean hasImage = draft.hasImage();
        int remaining = QuestionDraft.MAX_ITEMS - draft.items().size();
        runOperation(R.string.reading_clipboard, () -> {
            List<QuestionDraft.Item> items = readClip(clip, hasImage, remaining);
            return () -> {
                draft.items().addAll(items);
                renderContext();
                updateControls();
                context.post(() -> context.fullScroll(View.FOCUS_DOWN));
            };
        });
    }

    private void generate() {
        if (!canFillCurrentEditor() || getCurrentInputConnection() == null || pending != null) {
            return;
        }
        LocalSettings.Configuration config = new LocalSettings(this).configuration();
        if (!config.hasKey() || config.model.isEmpty()) {
            status.setText(R.string.need_configuration);
            return;
        }
        boolean useClipboard = draft.items().isEmpty();
        List<QuestionDraft.Item> prepared = draft.snapshot();
        ClipData clip = useClipboard ? currentClipboard() : null;
        if (useClipboard && clip == null) {
            status.setText(R.string.empty_clipboard);
            return;
        }
        if (!useClipboard && prepared.isEmpty()) {
            status.setText(R.string.empty_context);
            return;
        }
        Locale language = getResources().getConfiguration().getLocales().get(0);
        runOperation(R.string.generating, () -> {
            List<QuestionDraft.Item> items = useClipboard ? readClip(clip, false, QuestionDraft.MAX_ITEMS) : prepared;
            String answer = OpenAiTutor.answer(config, items, language);
            return () -> insertAnswer(answer);
        });
    }

    private interface Operation {
        Runnable run() throws IOException, JSONException, GeneralSecurityException;
    }

    private void runOperation(int progress, Operation operation) {
        int requestSession = session;
        pending = worker.submit(() -> {
            try {
                finishOperation(requestSession, operation.run());
            } catch (OpenAiTutor.Failure error) {
                finishOperation(requestSession, () -> status.setText(error.message));
            } catch (GeneralSecurityException error) {
                finishOperation(requestSession, () -> status.setText(R.string.key_read_failed));
            } catch (JSONException error) {
                finishOperation(requestSession, () -> status.setText(R.string.incompatible_response));
            } catch (SecurityException error) {
                finishOperation(requestSession, () -> status.setText(R.string.image_unreadable));
            } catch (IOException error) {
                finishOperation(requestSession, () -> status.setText(OpenAiTutor.connectionError(error)));
            }
        });
        updateControls();
        status.setText(progress);
    }

    private void finishOperation(int requestSession, Runnable result) {
        mainThread.post(() -> {
            if (session == requestSession) {
                pending = null;
                updateControls();
                result.run();
            }
        });
    }

    private ClipData currentClipboard() {
        return getSystemService(ClipboardManager.class).getPrimaryClip();
    }

    private List<QuestionDraft.Item> readClip(ClipData clip, boolean hasImage, int remaining) throws IOException {
        List<QuestionDraft.Item> items = new ArrayList<>();
        for (int i = 0; i < clip.getItemCount(); i++) {
            ClipData.Item item = clip.getItemAt(i);
            String text = item.getText() == null ? "" : item.getText().toString().trim();
            Uri uri = item.getUri();
            String mime = uri != null && "content".equals(uri.getScheme())
                ? getContentResolver().getType(uri) : null;
            byte[] image = null;
            if (Arrays.asList("image/png", "image/jpeg", "image/webp", "image/gif").contains(mime)) {
                if (hasImage) {
                    throw new OpenAiTutor.Failure(R.string.one_image);
                }
                try (InputStream stream = getContentResolver().openInputStream(uri)) {
                    if (stream == null) {
                        throw new OpenAiTutor.Failure(R.string.image_unreadable);
                    }
                    image = OpenAiTutor.readBytes(stream, QuestionDraft.MAX_IMAGE_BYTES, R.string.image_too_large);
                } catch (OpenAiTutor.Failure error) {
                    throw error;
                } catch (IOException error) {
                    throw new OpenAiTutor.Failure(R.string.image_unreadable);
                }
                hasImage = true;
            }
            if (!text.isEmpty() || image != null) {
                if (items.size() == remaining) {
                    throw new OpenAiTutor.Failure(R.string.context_full);
                }
                items.add(new QuestionDraft.Item(text, mime, image));
            }
        }
        if (items.isEmpty()) {
            throw new OpenAiTutor.Failure(R.string.empty_clipboard);
        }
        return items;
    }

    private void renderContext() {
        if (contextRows == null) {
            return;
        }
        contextRows.removeAllViews();
        List<QuestionDraft.Item> items = draft.items();
        context.getLayoutParams().height = dp(items.size() == 1 ? 76 : 144);
        context.requestLayout();
        for (QuestionDraft.Item item : items) {
            LinearLayout line = row(contextRows);
            if (item.image != null) {
                ImageView preview = new ImageView(this);
                preview.setContentDescription(getString(R.string.image_preview));
                preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
                preview.setImageBitmap(thumbnail(item.image));
                line.addView(preview, dp(64), dp(64));
            }
            if (item.image == null || !item.text.isEmpty()) {
                EditText text = new EditText(this);
                text.setTextSize(14);
                text.setMaxLines(2);
                text.setShowSoftInputOnFocus(false);
                text.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
                text.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
                text.setContentDescription(getString(R.string.context_text));
                text.setText(item.text);
                text.addTextChangedListener(new TextWatcher() {
                    @Override public void beforeTextChanged(CharSequence value, int start, int count, int after) {}
                    @Override public void onTextChanged(CharSequence value, int start, int before, int count) {
                        item.text = value.toString();
                    }
                    @Override public void afterTextChanged(Editable value) {}
                });
                line.addView(text, new LinearLayout.LayoutParams(0, -2, 1));
            } else {
                TextView label = new TextView(this);
                label.setText(R.string.image_preview);
                label.setPadding(dp(6), 0, dp(4), 0);
                line.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
            }
            line.addView(button(R.string.remove_item, () -> {
                draft.items().remove(item);
                renderContext();
                updateControls();
            }), -2, -2);
        }
    }

    private static Bitmap thumbnail(byte[] image) {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(image, 0, image.length, options);
        options.inJustDecodeBounds = false;
        options.inSampleSize = 1;
        while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > 256) {
            options.inSampleSize *= 2;
        }
        return BitmapFactory.decodeByteArray(image, 0, image.length, options);
    }

    private void insertAnswer(String answer) {
        InputConnection connection = getCurrentInputConnection();
        if (!canFillCurrentEditor() || connection == null || !isInputViewShown()) {
            return;
        }
        if (!TextUtils.isEmpty(connection.getSelectedText(0))) {
            status.setText(R.string.selection_present);
            return;
        }
        CharSequence before = connection.getTextBeforeCursor(1, 0);
        String prefix = TextUtils.isEmpty(before) || before.charAt(0) == '\n' ? "" : "\n";
        status.setText(connection.commitText(prefix + answer, 1) ? R.string.draft_filled : R.string.editor_rejected);
    }

    private boolean canFillCurrentEditor() {
        EditorInfo editor = getCurrentInputEditorInfo();
        if (editor == null || (editor.inputType & InputType.TYPE_MASK_CLASS) != InputType.TYPE_CLASS_TEXT) {
            return false;
        }
        int variation = editor.inputType & InputType.TYPE_MASK_VARIATION;
        return variation != InputType.TYPE_TEXT_VARIATION_PASSWORD
            && variation != InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            && variation != InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD;
    }

    private LinearLayout row(LinearLayout parent) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        parent.addView(row, -1, -2);
        return row;
    }

    private Button rowButton(LinearLayout row, int label, Runnable action) {
        Button button = button(label, action);
        row.addView(button, new LinearLayout.LayoutParams(0, -2, 1));
        return button;
    }

    private Button button(int label, Runnable action) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setText(label);
        button.setOnClickListener(view -> action.run());
        return button;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
