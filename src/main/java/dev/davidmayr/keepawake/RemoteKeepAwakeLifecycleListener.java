package dev.davidmayr.keepawake;

import com.intellij.ide.AppLifecycleListener;
import org.jetbrains.annotations.NotNull;

import java.util.List;

public final class RemoteKeepAwakeLifecycleListener implements AppLifecycleListener {
    @Override
    public void appFrameCreated(@NotNull List<String> commandLineArgs) {
        RemoteKeepAwakeService.getInstance().ensureStarted();
    }

    @Override
    public void appStarted() {
        RemoteKeepAwakeService.getInstance().ensureStarted();
    }
}
