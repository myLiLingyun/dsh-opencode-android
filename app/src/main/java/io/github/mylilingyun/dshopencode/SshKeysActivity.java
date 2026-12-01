package io.github.mylilingyun.dshopencode;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Bundle;
import android.text.InputType;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.util.ArrayList;
import java.util.List;

/** Secondary screen: one row per authorized_keys line, add/delete with confirmation. */
public final class SshKeysActivity extends AppCompatActivity {
    private RuntimeController controller;
    private RecyclerView list;
    private TextView emptyView;
    private final List<String> keys = new ArrayList<>();
    private Adapter adapter;

    @Override
    protected void attachBaseContext(android.content.Context newBase) {
        super.attachBaseContext(ThemeManager.wrap(newBase));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeManager.apply(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_ssh_keys);
        ThemeManager.applyControlTints(findViewById(android.R.id.content));
        ThemeManager.applyBars(this);
        controller = RuntimeController.get(this);

        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setNavigationIcon(R.drawable.ic_back);
        toolbar.setNavigationOnClickListener(v -> finish());

        list = findViewById(R.id.keyList);
        emptyView = findViewById(R.id.emptyView);
        list.setLayoutManager(new LinearLayoutManager(this));
        adapter = new Adapter();
        list.setAdapter(adapter);
        findViewById(R.id.addKey).setOnClickListener(v -> showAddDialog());
        reload();
    }

    private void reload() {
        keys.clear();
        keys.addAll(controller.getAuthorizedKeys());
        adapter.notifyDataSetChanged();
        emptyView.setVisibility(keys.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private final class Adapter extends RecyclerView.Adapter<Adapter.Holder> {
        final class Holder extends RecyclerView.ViewHolder {
            final TextView text;
            final MaterialButton delete;

            Holder(View v) {
                super(v);
                text = v.findViewById(R.id.keyText);
                delete = v.findViewById(R.id.deleteKey);
            }
        }

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new Holder(LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_ssh_key, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull Holder holder, int position) {
            String line = keys.get(position);
            holder.text.setText(SshKeys.display(line));
            holder.delete.setOnClickListener(v -> confirmDelete(holder.getBindingAdapterPosition()));
        }

        @Override
        public int getItemCount() {
            return keys.size();
        }
    }

    private void confirmDelete(int position) {
        if (position < 0 || position >= keys.size()) return;
        String line = keys.get(position);
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.delete_key_title)
                .setMessage(line)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.delete, (d, w) -> controller.removeAuthorizedKey(position, (ok, error) -> runOnUiThread(() -> {
                    if (ok) {
                        toast(getString(R.string.key_deleted));
                        reload();
                    } else {
                        toast(String.valueOf(error));
                    }
                })))
                .show();
    }

    private void showAddDialog() {
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        container.setPadding(pad, pad / 2, pad, 0);

        TextInputLayout til = new TextInputLayout(this);
        til.setHint(getString(R.string.key_hint));
        TextInputEditText input = new TextInputEditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setMinLines(3);
        input.setGravity(android.view.Gravity.TOP | android.view.Gravity.START);
        input.setTypeface(android.graphics.Typeface.MONOSPACE);
        til.addView(input);
        container.addView(til);

        final String[] clipboardCache = new String[1];
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.add_key_title)
                .setView(container)
                .setNeutralButton(R.string.paste_clipboard, null)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.confirm, null)
                .create();

        dialog.setOnShowListener(d -> {
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                String line = input.getText() == null ? "" : input.getText().toString().trim();
                if (!SshKeys.valid(line)) {
                    til.setError(getString(R.string.key_invalid));
                    return;
                }
                til.setError(null);
                controller.addAuthorizedKey(line, (ok, error) -> runOnUiThread(() -> {
                    if (ok) {
                        toast(getString(R.string.key_saved));
                        dialog.dismiss();
                        reload();
                    } else if ("duplicate".equals(error)) {
                        til.setError(getString(R.string.key_duplicate));
                    } else {
                        til.setError(String.valueOf(error));
                    }
                }));
            });
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
                if (clipboardCache[0] == null) {
                    clipboardCache[0] = readClipboard();
                }
                if (clipboardCache[0].isEmpty()) {
                    toast(getString(R.string.clipboard_empty));
                    return;
                }
                new MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.clipboard_title)
                        .setMessage(clipboardCache[0])
                        .setNegativeButton(R.string.cancel, null)
                        .setPositiveButton(R.string.clipboard_use, (dd, ww) -> {
                            input.setText(clipboardCache[0]);
                            input.setSelection(clipboardCache[0].length());
                        })
                        .show();
            });
        });
        dialog.show();
    }

    private String readClipboard() {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null || !cm.hasPrimaryClip() || cm.getPrimaryClip() == null) return "";
        ClipData clip = cm.getPrimaryClip();
        if (clip.getItemCount() == 0) return "";
        CharSequence text = clip.getItemAt(0).coerceToText(this);
        return text == null ? "" : text.toString().trim();
    }

    private void toast(String text) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
    }
}
