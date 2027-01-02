package com.nimbusbg.npuspike;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.io.InputStream;

/** Choose the model file, start, watch the report grow, copy it. */
public final class MainActivity extends Activity
{
    private static final int PICK = 1;
    private static final String PREFS = "choice", MODEL = "model";

    private final Handler main = new Handler(Looper.getMainLooper());
    private TextView chosen, report;
    private ScrollView scroll;
    private Button choose, run;
    private Uri model;
    private boolean running;
    private String shown = "";

    private final ServiceConnection connection = new ServiceConnection()
    {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) { }

        @Override public void onServiceDisconnected(ComponentName name) { finished(); }   // the test's process is gone
    };

    private final Runnable refresh = new Runnable()
    {
        @Override public void run()
        {
            show();
            if (running) { main.postDelayed(this, 500); }
        }
    };

    @Override
    protected void onCreate(Bundle state)
    {
        super.onCreate(state);
        int pad = Math.round(16 * getResources().getDisplayMetrics().density);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(pad, pad, pad, pad);
        page.setFitsSystemWindows(true);
        page.addView(text(R.string.app_name, 22));
        page.addView(text(R.string.intro, 15));
        chosen = text(R.string.no_file, 15);
        page.addView(chosen);
        choose = button(R.string.choose, this::pick);
        run = button(R.string.start, this::startOrStop);
        page.addView(choose);
        page.addView(run);
        page.addView(button(R.string.copy, this::copy));
        report = new TextView(this);
        report.setTextSize(13);
        report.setTextIsSelectable(true);
        scroll = new ScrollView(this);
        scroll.addView(report);
        page.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(page);

        String saved = getSharedPreferences(PREFS, MODE_PRIVATE).getString(MODEL, null);
        if (saved != null && isModel(Uri.parse(saved))) { use(Uri.parse(saved)); }
        if (!Phone.processorFits())
        {
            chosen.setText(R.string.wrong_processor);
            choose.setEnabled(false);
        }
        run.setEnabled(model != null && choose.isEnabled());
        show();
    }

    private TextView text(int words, int size)
    {
        TextView v = new TextView(this);
        v.setText(words);
        v.setTextSize(size);
        v.setPadding(0, 0, 0, Math.round(8 * getResources().getDisplayMetrics().density));
        return v;
    }

    private Button button(int words, Runnable action)
    {
        Button b = new Button(this);
        b.setText(words);
        b.setAllCaps(false);
        b.setOnClickListener(v -> action.run());
        return b;
    }

    private void pick()
    {
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*"), PICK);
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data)
    {
        super.onActivityResult(request, result, data);
        if (request != PICK || result != RESULT_OK || data == null || data.getData() == null) { return; }
        Uri picked = data.getData();
        if (!isModel(picked))
        {
            Toast.makeText(this, R.string.not_gguf, Toast.LENGTH_LONG).show();
            return;
        }
        // kept, so that the next start does not ask again
        getContentResolver().takePersistableUriPermission(picked, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(MODEL, picked.toString()).apply();
        use(picked);
        run.setEnabled(true);
    }

    private void use(Uri picked)
    {
        model = picked;
        String name = picked.getLastPathSegment();
        try (android.database.Cursor c = getContentResolver().query(picked, new String[]{OpenableColumns.DISPLAY_NAME},
                null, null, null))
        {
            if (c != null && c.moveToFirst()) { name = c.getString(0); }
        }
        chosen.setText(name);
    }

    private boolean isModel(Uri file)
    {
        try (InputStream in = getContentResolver().openInputStream(file))
        {
            byte[] start = new byte[4];
            return in != null && in.read(start) == 4 && new String(start, "US-ASCII").equals("GGUF");
        }
        catch (IOException | SecurityException e) { return false; }
    }

    private void startOrStop()
    {
        if (running)
        {
            Report.askToStop(this);
            run.setEnabled(false);   // until the batch in progress is done
            return;
        }
        Report.clear(this);
        running = true;
        run.setText(R.string.stop);
        choose.setEnabled(false);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        Intent test = new Intent(this, BenchService.class).setData(model);
        bindService(test, connection, BIND_AUTO_CREATE | BIND_IMPORTANT);
        main.post(refresh);
    }

    private void finished()
    {
        if (!running) { return; }
        running = false;
        unbindService(connection);   // or Android would start the test again
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        run.setText(R.string.start);
        run.setEnabled(true);
        choose.setEnabled(true);
        if (!Report.read(this).trim().endsWith(Report.END)) { Report.add(this, getString(R.string.died)); }
        show();
    }

    private void show()
    {
        String now = Report.read(this);
        if (now.equals(shown)) { return; }
        shown = now;
        report.setText(now);
        scroll.post(() -> scroll.fullScroll(ScrollView.FOCUS_DOWN));
    }

    private void copy()
    {
        ((ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE))
                .setPrimaryClip(ClipData.newPlainText(getString(R.string.app_name), Report.read(this)));
        Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show();
    }

    @Override
    protected void onDestroy()
    {
        main.removeCallbacks(refresh);
        if (running)
        {
            Report.askToStop(this);
            running = false;
            unbindService(connection);
        }
        super.onDestroy();
    }
}
