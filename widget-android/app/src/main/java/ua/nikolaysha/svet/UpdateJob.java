package ua.nikolaysha.svet;

import android.app.job.JobParameters;
import android.app.job.JobService;

/** Фоновое обновление раз в 15 минут */
public class UpdateJob extends JobService {
    @Override public boolean onStartJob(JobParameters p) {
        SvetWidget.crashLog(this);
        new Thread(() -> {
            boolean ok = SvetWidget.fetchSafe(this);
            SvetWidget.renderAll(this);
            jobFinished(p, !ok);
        }).start();
        return true;
    }
    @Override public boolean onStopJob(JobParameters p) { return true; }
}
