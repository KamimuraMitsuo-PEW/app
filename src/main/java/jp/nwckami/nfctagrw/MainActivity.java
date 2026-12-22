package jp.nwckami.nfctagrw;

import android.app.PendingIntent;
import android.content.Intent;
import android.content.IntentFilter;
import android.nfc.NdefMessage;
import android.nfc.NdefRecord;
import android.nfc.NfcAdapter;
import android.nfc.Tag;
import android.nfc.tech.Ndef;
import android.nfc.tech.NfcA;
import android.nfc.tech.NdefFormatable;
import android.os.Bundle;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import android.app.Activity;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public class MainActivity extends Activity implements NfcAdapter.ReaderCallback {
    private NfcAdapter nfcAdapter;
    private PendingIntent pendingIntent;
    private EditText nowInput;
    private EditText onInput;
    private EditText offInput;
    private EditText dlyInput;
    private String pendingData = null;
    private Spinner modeSpinner;
    private TextView statusView;
    private TextView rawView;
    private boolean writePending = false;
    private boolean readMode = false;
    private java.util.List<byte[]> pendingRawCommands = null;
    private final ExecutorService tagExecutor = Executors.newSingleThreadExecutor();
    private final AtomicBoolean tagOperationInProgress = new AtomicBoolean(false);
    private static final String[] MODES = {"off", "tei", "rus"};

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad, pad, pad);

        statusView = new TextView(this);
        statusView.setText("WRITEかREADを押して、タグをかざしてください");
        statusView.setTextSize(16);
        root.addView(statusView);

        Button fmt2k = new Button(this);
        fmt2k.setText("コマンド");
        fmt2k.setOnClickListener(v -> queueFormat("A2 03 E1 10 EE 00"));
        root.addView(row("初期化", fmt2k, null));

        nowInput = timeInput("15:00");
        root.addView(row("時刻", nowInput, () ->
                validTime(nowInput, "時刻") ? "now=" + nowInput.getText().toString().trim() : null));

        modeSpinner = new Spinner(this);
        modeSpinner.setAdapter(new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_dropdown_item,
                new String[]{"OFF", "TEI", "RUS"}));
        root.addView(row("モード", modeSpinner, () ->
                "mode=" + MODES[modeSpinner.getSelectedItemPosition()]));

        onInput = timeInput("18:00");
        root.addView(row("ON", onInput, () ->
                validTime(onInput, "ON") ? "on=" + onInput.getText().toString().trim() : null));

        offInput = timeInput("21:00");
        root.addView(row("OFF", offInput, () ->
                validTime(offInput, "OFF") ? "off=" + offInput.getText().toString().trim() : null));

        dlyInput = new EditText(this);
        dlyInput.setHint("30");
        dlyInput.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        root.addView(row("遅れ", dlyInput, () ->
                validDly() ? "dly=" + dlyInput.getText().toString().trim() : null));

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        Button writeButton = new Button(this);
        writeButton.setText("WRITE");
        writeButton.setTextSize(18);
        writeButton.setOnClickListener(v -> {
            if (!validate()) return;
            pendingData = buildData();
            readMode = false;
            writePending = true;
            statusView.setText("書き込み待ち：" + pendingData + "　タグをかざしてください");
        });
        Button readButton = new Button(this);
        readButton.setText("READ");
        readButton.setTextSize(18);
        readButton.setOnClickListener(v -> {
            readMode = true;
            writePending = false;
            pendingRawCommands = null;
            statusView.setText("読み取り待ち：タグをかざしてください");
        });
        Button finishButton = new Button(this);
        finishButton.setText("終了");
        finishButton.setTextSize(18);
        finishButton.setOnClickListener(v -> {
            readMode = false;
            writePending = false;
            pendingData = null;
            pendingRawCommands = null;
            statusView.setText("動作を終了しました");
        });
        LinearLayout.LayoutParams equalWidth = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        buttons.addView(writeButton, equalWidth);
        buttons.addView(readButton, equalWidth);
        buttons.addView(finishButton, equalWidth);
        root.addView(buttons);

        root.addView(label("Readしたデータ"));
        rawView = new TextView(this);
        rawView.setTextSize(16);
        rawView.setPadding(16, 16, 16, 16);
        rawView.setBackgroundColor(0xFFEEEEEE);
        rawView.setMinHeight(160);
        rawView.setSingleLine(false);
        rawView.setHorizontallyScrolling(false);
        rawView.setBreakStrategy(android.text.Layout.BREAK_STRATEGY_SIMPLE);
        rawView.setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE);
        root.addView(rawView);

        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.addView(root);
        setContentView(scroll);

        nfcAdapter = NfcAdapter.getDefaultAdapter(this);
        if (nfcAdapter == null) {
            statusView.setText("このスマホはNFCに対応していません");
        } else if (!nfcAdapter.isEnabled()) {
            statusView.setText("NFCがオフです。設定でオンにしてください");
        }
        pendingIntent = PendingIntent.getActivity(this, 0,
                new Intent(this, getClass()).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_MUTABLE);
        handleIntent(getIntent());
    }

    private TextView label(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setPadding(0, 24, 0, 4);
        return tv;
    }

    private interface DataSupplier { String get(); }

    private EditText timeInput(String hint) {
        EditText input = new EditText(this);
        input.setHint(hint);
        input.setInputType(android.text.InputType.TYPE_CLASS_DATETIME
                | android.text.InputType.TYPE_DATETIME_VARIATION_TIME);
        return input;
    }

    private LinearLayout row(String name, android.view.View field, DataSupplier supplier) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        TextView label = new TextView(this);
        label.setText(name);
        label.setTextSize(18);
        row.addView(label, new LinearLayout.LayoutParams(
                (int) (88 * getResources().getDisplayMetrics().density),
                LinearLayout.LayoutParams.WRAP_CONTENT));
        row.addView(field, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        if (supplier != null) {
            Button single = new Button(this);
            single.setText("書込");
            single.setOnClickListener(v -> {
                String data = supplier.get();
                if (data == null) return;
                pendingData = data;
                readMode = false;
                writePending = true;
                statusView.setText("書き込み待ち：" + data + "　タグをかざしてください");
            });
            row.addView(single);
        }
        return row;
    }

    private boolean validTime(EditText input, String name) {
        if (!input.getText().toString().trim().matches("([01]\\d|2[0-3]):[0-5]\\d")) {
            toast(name + " は HH:MM（24時間表示）で入力してください");
            return false;
        }
        return true;
    }

    private boolean validDly() {
        if (!dlyInput.getText().toString().trim().matches("\\d+")) {
            toast("dly は数字で入力してください");
            return false;
        }
        return true;
    }

    private boolean validate() {
        return validTime(nowInput, "now") && validTime(onInput, "on")
                && validTime(offInput, "off") && validDly();
    }

    private String buildData() {
        return "now=" + nowInput.getText().toString().trim()
                + ";mode=" + MODES[modeSpinner.getSelectedItemPosition()]
                + ";on=" + onInput.getText().toString().trim()
                + ";off=" + offInput.getText().toString().trim()
                + ";dly=" + dlyInput.getText().toString().trim();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (nfcAdapter != null) {
            // Reader Modeで常時ポーリングし、LPCDの間欠動作を避ける
            Bundle options = new Bundle();
            options.putInt(NfcAdapter.EXTRA_READER_PRESENCE_CHECK_DELAY, 100);
            nfcAdapter.enableReaderMode(this, this,
                    NfcAdapter.FLAG_READER_NFC_A
                            | NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK
                            | NfcAdapter.FLAG_READER_NO_PLATFORM_SOUNDS,
                    options);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (nfcAdapter != null) nfcAdapter.disableReaderMode(this);
    }

    @Override
    protected void onDestroy() {
        tagExecutor.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onTagDiscovered(Tag tag) {
        handleTag(tag);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleIntent(intent);
    }

    private void handleIntent(Intent intent) {
        Tag tag = intent.getParcelableExtra(NfcAdapter.EXTRA_TAG);
        if (tag != null) handleTag(tag);
    }

    private void handleTag(Tag tag) {
        if (!tagOperationInProgress.compareAndSet(false, true)) return;
        final java.util.List<byte[]> rawCommands = pendingRawCommands;
        final boolean shouldWrite = writePending;
        final boolean shouldRead = readMode;
        final String data = pendingData;
        tagExecutor.execute(() -> {
            try {
                if (rawCommands != null) {
                    sendRaw(tag, rawCommands);
                } else if (shouldWrite) {
                    writeTag(tag, data);
                } else if (shouldRead) {
                    readTag(tag);
                }
            } finally {
                tagOperationInProgress.set(false);
            }
        });
    }

    private void readTag(Tag tag) {
        Ndef ndef = Ndef.get(tag);
        if (ndef == null) {
            setStatus("NDEF形式のタグではありません（未フォーマットかも）");
            setRaw("");
            return;
        }
        try {
            ndef.connect();
            NdefMessage message = ndef.getNdefMessage();
            if (message == null || message.getRecords().length == 0) {
                setStatus("タグは空でした");
                setRaw("");
                return;
            }
            String text = recordToText(message.getRecords()[0]);
            setRaw(text.replace(";", ";\n"));
            runOnUiThread(() -> parseIntoFields(text));
            setStatus("読み取りました。離して近づけるとまた読み取ります");
        } catch (Exception e) {
            setStatus("読み取り失敗：" + e.getMessage());
        } finally {
            try {
                ndef.close();
            } catch (Exception ignored) {
            }
        }
    }

    private String recordToText(NdefRecord record) {
        byte[] payload = record.getPayload();
        if (record.getTnf() == NdefRecord.TNF_WELL_KNOWN
                && java.util.Arrays.equals(record.getType(), NdefRecord.RTD_TEXT)
                && payload.length > 0) {
            int langLen = payload[0] & 0x3F;
            boolean utf16 = (payload[0] & 0x80) != 0;
            return new String(payload, 1 + langLen, payload.length - 1 - langLen,
                    utf16 ? StandardCharsets.UTF_16 : StandardCharsets.UTF_8);
        }
        return new String(payload, StandardCharsets.UTF_8);
    }

    private void parseIntoFields(String text) {
        for (String line : text.split("[;\\r\\n]+")) {
            String[] kv = line.split("=", 2);
            if (kv.length != 2) continue;
            String key = kv[0].trim().toLowerCase(Locale.ROOT);
            String value = kv[1].trim();
            switch (key) {
                case "now":
                    nowInput.setText(value);
                    break;
                case "on":
                    onInput.setText(value);
                    break;
                case "off":
                    offInput.setText(value);
                    break;
                case "dly":
                    dlyInput.setText(value);
                    break;
                case "mode":
                    for (int i = 0; i < MODES.length; i++) {
                        if (MODES[i].equals(value)) modeSpinner.setSelection(i);
                    }
                    break;
            }
        }
    }

    private void writeTag(Tag tag, String data) {
        NdefMessage message = new NdefMessage(
                NdefRecord.createTextRecord("ja", data));
        try {
            Ndef ndef = Ndef.get(tag);
            if (ndef != null) {
                ndef.connect();
                if (!ndef.isWritable()) {
                    setStatus("このタグは書き込み不可です");
                    ndef.close();
                    return;
                }
                if (message.getByteArrayLength() > ndef.getMaxSize()) {
                    setStatus("データがタグ容量を超えています");
                    ndef.close();
                    return;
                }
                ndef.writeNdefMessage(message);
                ndef.close();
            } else {
                NdefFormatable formatable = NdefFormatable.get(tag);
                if (formatable == null) {
                    setStatus("書き込める形式のタグではありません");
                    return;
                }
                formatable.connect();
                formatable.format(message);
                formatable.close();
            }
            setRaw(data.replace(";", ";\n"));
            setStatus("書き込みました。離して近づけるとまた書き込みます（止めるにはREAD）");
            runOnUiThread(() -> toast("書き込み完了"));
        } catch (Exception e) {
            setStatus("書き込み失敗：" + e.getMessage());
        }
    }

    private void queueFormat(String ccWrite) {
        // CCと空のNDEF TLVを書いてNDEF書き込み可能にする
        readMode = false;
        pendingRawCommands = java.util.Arrays.asList(
                parseHex(ccWrite), parseHex("A2 04 03 00 FE 00"));
        statusView.setText("フォーマット待ち：タグをかざしてください（CCは一度書くと戻せません）");
    }

    private void sendRaw(Tag tag, java.util.List<byte[]> commands) {
        NfcA nfcA = NfcA.get(tag);
        if (nfcA == null) { setStatus("NfcA対応タグではありません"); return; }
        StringBuilder log = new StringBuilder();
        try {
            nfcA.connect();
            for (byte[] cmd : commands) {
                byte[] resp = nfcA.transceive(cmd);
                log.append("> ").append(toHex(cmd)).append("\n< ")
                        .append(resp == null || resp.length == 0 ? "(応答なし)" : toHex(resp))
                        .append("\n");
            }
            setRaw(log.toString());
            setStatus("コマンドを送りました。離して近づけるとまた送ります（止めるにはREAD）");
        } catch (Exception e) {
            setRaw(log.toString());
            setStatus("raw送信失敗：" + e.getMessage());
        } finally {
            try {
                nfcA.close();
            } catch (Exception ignored) {
            }
        }
    }

    private void setStatus(String text) {
        runOnUiThread(() -> statusView.setText(text));
    }

    private void setRaw(String text) {
        runOnUiThread(() -> rawView.setText(text));
    }

    private byte[] parseHex(String text) {
        String hex = text.replaceAll("[^0-9A-Fa-f]", "");
        if (hex.isEmpty() || hex.length() % 2 != 0) return null;
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    private String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(String.format(Locale.ROOT, "%02X", b));
        }
        return sb.toString();
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }
}
