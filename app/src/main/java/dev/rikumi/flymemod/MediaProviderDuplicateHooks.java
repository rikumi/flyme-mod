package dev.rikumi.flymemod;

import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import java.io.File;
import java.lang.reflect.Method;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

final class MediaProviderDuplicateHooks {
    static final String PACKAGE_NAME = "com.android.providers.media.module";
    private static final String MEDIA_PROVIDER = "com.android.providers.media.MediaProvider";

    static void install(ClassLoader loader, SignalHooks.Installer installer,
                        Consumer<Method> deoptimize, BooleanSupplier enabled,
                        BiConsumer<String, Throwable> log) throws ReflectiveOperationException {
        Class<?> mediaProvider = loader.loadClass(MEDIA_PROVIDER);
        Method target = mediaProvider.getDeclaredMethod("getFilesInDirectoryForFuse", String.class, int.class);
        deoptimize.accept(target);
        installer.hook(MEDIA_PROVIDER, "getFilesInDirectoryForFuse", chain -> {
            Object result = chain.proceed();
            if (!enabled.getAsBoolean() || !(result instanceof String[])) return result;
            Object dirArg = chain.getArg(0);
            if (!(dirArg instanceof String)) return result;
            String directory = (String) dirArg;
            if (directory.isEmpty()) return result;
            return MediaProviderDuplicateFilter.filter((String[]) result, name -> isDirectDirectory(directory, name));
        }, String.class, int.class);
        log.accept("MediaProvider duplicate directory entry filter installed", null);
    }

    private static boolean isDirectDirectory(String directory, String name) {
        String childPath = directory.endsWith("/") ? directory + name : directory + "/" + name;
        try {
            return OsConstants.S_ISDIR(Os.lstat(childPath).st_mode);
        } catch (ErrnoException e) {
            return new File(directory, name).isDirectory();
        }
    }

    private MediaProviderDuplicateHooks() {}
}
