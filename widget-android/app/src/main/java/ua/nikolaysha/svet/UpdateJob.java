package ua.nikolaysha.svet;

import android.app.job.JobParameters;
import android.app.job.JobService;

/** Фоновое обновление раз в 15 минут */
public class UpdateJob extends JobService {
    @Override public boolean onStartJob(JobParameters p) {
        new Thread(() -> {
            boolean ok = false;
            try { ok = SvetWidget.fetch(this); } catch (Exception ignored) { }
            SvetWidget.renderAll(this);
            jobFinished(p, !ok);
        }).start();
        return true;
    }
    @Override public boolean onStopJob(JobParameters p) { return true; }
}
