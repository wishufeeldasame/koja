package koja.runtime;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 프로젝트 파일({@code project.json})에 대한 프로세스 내부·외부 공용 쓰기 잠금.
 * 검수 저장({@code KojaApp})과 파이프라인 저장({@code Pipeline})이 같은 잠금을 잡아
 * 디스크 지문 확인과 원자적 저장 사이에 다른 창이 끼어드는 경합을 막는다(D-087).
 */
public final class ProjectLock implements AutoCloseable {
    private static final ConcurrentHashMap<Path, ReentrantLock> IN_PROCESS_LOCKS = new ConcurrentHashMap<>();
    private static final long POLL_MILLIS = 20L;
    private static final long DEFAULT_TIMEOUT_MILLIS = 5_000L;

    private final ReentrantLock threadLock;
    private final FileChannel channel;
    private final FileLock fileLock;

    private ProjectLock(ReentrantLock threadLock, FileChannel channel, FileLock fileLock) {
        this.threadLock = threadLock;
        this.channel = channel;
        this.fileLock = fileLock;
    }

    /** {@code projectFile}에 대한 쓰기 잠금을 잡는다. 다른 창·스레드가 저장 중이면 잠시 기다린 뒤 잡는다. */
    public static ProjectLock acquire(Path projectFile) throws IOException, InterruptedException {
        Objects.requireNonNull(projectFile, "projectFile");
        return acquire(AppPaths.projectLockFile(projectFile), DEFAULT_TIMEOUT_MILLIS);
    }

    static ProjectLock acquire(Path lockFile, long timeoutMillis) throws IOException, InterruptedException {
        Path key = lockFile.toAbsolutePath().normalize();
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(1L, timeoutMillis));
        ReentrantLock threadLock = IN_PROCESS_LOCKS.computeIfAbsent(key, ignored -> new ReentrantLock());
        if (threadLock.isHeldByCurrentThread()) {
            throw new IllegalStateException("같은 스레드에서 프로젝트 쓰기 잠금을 중복 획득할 수 없습니다: " + key);
        }
        long remainingNanos = deadline - System.nanoTime();
        if (remainingNanos <= 0 || !threadLock.tryLock(remainingNanos, TimeUnit.NANOSECONDS)) {
            throw new IOException("다른 작업이 project.json을 저장하는 중입니다. 잠시 뒤 다시 시도하세요.");
        }

        FileChannel lockChannel = null;
        FileLock fileLock = null;
        try {
            Path parent = key.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            lockChannel = FileChannel.open(key, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            while (true) {
                if (Thread.interrupted()) {
                    throw new InterruptedException("프로젝트 쓰기 잠금 대기 취소");
                }
                try {
                    fileLock = lockChannel.tryLock();
                    if (fileLock != null) {
                        return new ProjectLock(threadLock, lockChannel, fileLock);
                    }
                } catch (OverlappingFileLockException ignored) {
                    // 다른 경로 표기로 열린 동일 파일 잠금이 풀릴 때까지 잠시 대기한다.
                }
                long leftMillis = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
                if (leftMillis <= 0) {
                    throw new IOException("다른 창에서 project.json을 저장하는 중입니다. 잠시 뒤 다시 시도하세요.");
                }
                Thread.sleep(Math.min(POLL_MILLIS, leftMillis));
            }
        } catch (Throwable t) {
            if (fileLock != null) {
                try {
                    fileLock.release();
                } catch (IOException ignored) {
                    // 정리 예외 무시
                }
            }
            if (lockChannel != null) {
                try {
                    lockChannel.close();
                } catch (IOException ignored) {
                    // 정리 예외 무시
                }
            }
            threadLock.unlock();
            throw t;
        }
    }

    @Override
    public void close() throws IOException {
        IOException error = null;
        try {
            fileLock.release();
        } catch (IOException e) {
            error = e;
        } finally {
            try {
                channel.close();
            } catch (IOException e) {
                if (error == null) {
                    error = e;
                } else {
                    error.addSuppressed(e);
                }
            } finally {
                threadLock.unlock();
            }
        }
        if (error != null) {
            throw error;
        }
    }
}
