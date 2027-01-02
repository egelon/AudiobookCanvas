package com.nimbusbg.npuspike;

import android.app.Service;
import android.content.Intent;
import android.net.Uri;
import android.os.Binder;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.Process;

import java.nio.charset.StandardCharsets;

/** Runs the test once in its own process ({@code :bench}), then ends that process. */
public final class BenchService extends Service
{
    private static final int THREADS = 4;   // the app's default

    private boolean started;

    /** The screen stays bound while it is open, which keeps this process as important as the screen. */
    @Override
    public IBinder onBind(Intent intent)
    {
        // A report that has begun: Android brought this process back after a crash. The screen ends it.
        if (!started && intent.getData() != null && Report.read(this).isEmpty())
        {
            started = true;
            Uri model = intent.getData();
            new Thread(() -> measure(model), "bench").start();
        }
        return new Binder();
    }

    private void measure(Uri model)
    {
        try (ParcelFileDescriptor file = getContentResolver().openFileDescriptor(model, "r"))
        {
            long cpus = Phone.slowerCores();
            Report.add(this, "AI CHIP READING TEST");
            Report.add(this, Phone.name());
            Report.add(this, "model file " + file.getStatSize() / 1000000 + " MB, " + THREADS + " threads, cores "
                    + (cpus == 0 ? "any" : Long.toBinaryString(cpus)));
            NpuBench.run(file.getFd(), THREADS, cpus, new NpuBench.Listener()
            {
                @Override public void say(byte[] line)
                {
                    Report.add(BenchService.this, new String(line, StandardCharsets.UTF_8));
                }

                @Override public boolean stop() { return Report.stopAsked(BenchService.this); }

                @Override public byte[] health()
                {
                    return Phone.health(BenchService.this).getBytes(StandardCharsets.UTF_8);
                }
            });
        }
        catch (Exception | LinkageError e)
        {
            Report.add(this, "RESULT: the test could not run: " + e);
        }
        if (Report.stopAsked(this)) { Report.add(this, "Stopped."); }
        Report.add(this, Report.END);
        Process.killProcess(Process.myPid());   // gives the model's gigabytes back at once
    }
}
