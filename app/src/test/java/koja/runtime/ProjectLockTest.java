package koja.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ProjectLockTest {
    @TempDir
    Path tmp;

    @Test
    void serializesConcurrentWritersAndTimesOutWhenHeld() throws Exception {
        Path lockFile = tmp.resolve("locks").resolve("test.lock");
        CountDownLatch acquired = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean secondEntered = new AtomicBoolean(false);
        AtomicReference<Throwable> workerError = new AtomicReference<>();

        Thread holder = new Thread(() -> {
            try (ProjectLock ignored = ProjectLock.acquire(lockFile, 2_000)) {
                acquired.countDown();
                release.await(5, TimeUnit.SECONDS);
            } catch (Throwable t) {
                workerError.set(t);
            }
        });
        holder.start();
        assertTrue(acquired.await(5, TimeUnit.SECONDS));

        // 잠금이 잡힌 동안 짧은 타임아웃은 실패한다.
        assertThrows(IOException.class, () -> ProjectLock.acquire(lockFile, 80));

        // 잠금이 풀리면 대기 중인 스레드가 이어서 잡는다.
        Thread waiter = new Thread(() -> {
            try (ProjectLock ignored = ProjectLock.acquire(lockFile, 2_000)) {
                secondEntered.set(true);
            } catch (Throwable t) {
                workerError.set(t);
            }
        });
        waiter.start();
        Thread.sleep(40);
        release.countDown();
        holder.join(5_000);
        waiter.join(5_000);

        assertEquals(null, workerError.get());
        assertTrue(secondEntered.get());
    }

    @Test
    void projectLockKeyNormalizesWindowsCaseAndHandlesKoreanPaths() {
        Path lower = tmp.resolve("프로젝트 A").resolve("project.json");
        Path upper = tmp.resolve("프로젝트 A").resolve("PROJECT.JSON");

        String winLower = AppPaths.projectLockKey(lower, "Windows 11");
        String winUpper = AppPaths.projectLockKey(upper, "Windows 11");
        assertEquals(winLower, winUpper);
        assertEquals(64, winLower.length());

        String macLower = AppPaths.projectLockKey(lower, "Mac OS X");
        String macUpper = AppPaths.projectLockKey(upper, "Mac OS X");
        assertNotEquals(macLower, macUpper);
    }
}
