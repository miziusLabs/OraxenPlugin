package io.th0rgal.oraxen.pack.upload;

import io.th0rgal.oraxen.utils.SchedulerUtil;

import java.util.function.BooleanSupplier;
import java.util.function.Function;

final class UploadQueue {
    private volatile Object latest;

    // Serialize access to the provider. Only the latest request may publish on the global thread.
    void submit(Function<BooleanSupplier, Runnable> upload) {
        Object request = new Object();
        latest = request;
        SchedulerUtil.runTaskAsync(() -> {
            Runnable publish;
            synchronized (this) {
                if (latest != request) return;
                publish = upload.apply(() -> latest == request);
            }
            if (publish != null && latest == request) SchedulerUtil.runTask(() -> {
                if (latest == request) publish.run();
            });
        });
    }

    void cancel() {
        latest = null;
    }
}
