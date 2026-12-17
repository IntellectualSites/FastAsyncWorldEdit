package com.fastasyncworldedit.bukkit.adapter;

import com.fastasyncworldedit.core.Fawe;
import com.fastasyncworldedit.core.configuration.Settings;
import com.fastasyncworldedit.core.queue.IChunkSet;
import com.fastasyncworldedit.core.queue.IQueueExtent;
import com.fastasyncworldedit.core.queue.implementation.QueueHandler;
import com.fastasyncworldedit.core.util.MemUtil;
import com.fastasyncworldedit.core.util.task.FaweThreadUtil;
import com.sk89q.worldedit.extent.Extent;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

@SuppressWarnings({"rawtypes", "unchecked"})
class AbstractBukkitGetBlocksTest {

	@Test
	void loadedChunkIsAppliedOnMainAfterWorkerReleasesLocks() throws Exception {
		try (Fixture fixture = new Fixture()) {
			Extent workerExtent = mock(Extent.class);
			Extent mainExtent = mock(Extent.class);
			IChunkSet set = mock(IChunkSet.class);
			Future<?> result = fixture.onWorker(() -> {
				FaweThreadUtil.setCurrentExtent(workerExtent);
				return fixture.call(set, true, null);
			});

			assertFalse(result.isDone());
			assertTrue(fixture.applied.isEmpty());
			assertTrue(fixture.blocks.forceLoadSections);
			assertTrue(fixture.blocks.callLock.tryLock());
			fixture.blocks.callLock.unlock();
			synchronized (fixture.blocks) {
				assertEquals(1, fixture.mainTasks.size());
			}

			FaweThreadUtil.setCurrentExtent(mainExtent);
			fixture.drainMain();

			assertNull(result.get(5, TimeUnit.SECONDS));
			assertEquals(1, fixture.applied.size());
			Applied applied = fixture.applied.get(0);
			assertSame(set, applied.set());
			assertSame(fixture.chunk, applied.chunk());
			assertEquals(1, applied.copyKey());
			assertTrue(applied.createCopy());
			assertTrue(applied.mainThread());
			assertFalse(applied.forceLoadSections());
			assertSame(workerExtent, applied.extent());
			assertSame(mainExtent, FaweThreadUtil.getCurrentExtent());
			assertTrue(fixture.blocks.forceLoadSections);
		}
	}

	@Test
	void mainThreadCallAppliesImmediatelyAndRestoresSectionLoading() throws Exception {
		try (Fixture fixture = new Fixture()) {
			Extent mainExtent = mock(Extent.class);
			FaweThreadUtil.setCurrentExtent(mainExtent);
			Future<?> result = fixture.call(mock(IChunkSet.class), true, null);

			assertNull(result);
			assertTrue(fixture.mainTasks.isEmpty());
			assertEquals(1, fixture.applied.size());
			assertTrue(fixture.applied.get(0).mainThread());
			assertFalse(fixture.applied.get(0).forceLoadSections());
			assertSame(mainExtent, fixture.applied.get(0).extent());
			assertSame(mainExtent, FaweThreadUtil.getCurrentExtent());
			assertTrue(fixture.blocks.forceLoadSections);
		}
	}

	@Test
	void otherAdaptersApplyImmediatelyOnWorkerThroughLegacyOverload() throws Exception {
		try (Fixture fixture = new Fixture()) {
			doReturn(false).when(fixture.blocks).requiresMainThreadWrites();
			doAnswer(invocation -> {
				fixture.applied.add(new Applied(
						invocation.getArgument(0), invocation.getArgument(3), invocation.getArgument(2),
						fixture.blocks.createCopy, Thread.currentThread() == fixture.mainThread,
						fixture.blocks.forceLoadSections, FaweThreadUtil.getCurrentExtent()
				));
				return null;
			}).when(fixture.blocks).internalCall(any(), any(), anyInt(), any(), any());
			IChunkSet set = mock(IChunkSet.class);
			Extent workerExtent = mock(Extent.class);
			Future<?> result = fixture.onWorker(() -> {
				FaweThreadUtil.setCurrentExtent(workerExtent);
				return fixture.call(set, true, null);
			});

			assertNull(result);
			assertTrue(fixture.mainTasks.isEmpty());
			assertEquals(1, fixture.applied.size());
			assertSame(set, fixture.applied.get(0).set());
			assertSame(fixture.chunk, fixture.applied.get(0).chunk());
			assertEquals(1, fixture.applied.get(0).copyKey());
			assertFalse(fixture.applied.get(0).mainThread());
			assertFalse(fixture.applied.get(0).forceLoadSections());
			assertSame(workerExtent, fixture.applied.get(0).extent());
			assertTrue(fixture.blocks.forceLoadSections);
		}
	}

	@Test
	void queuedCallsKeepTheirOwnCopyFlagAndKey() throws Exception {
		try (Fixture fixture = new Fixture()) {
			IChunkSet firstSet = mock(IChunkSet.class);
			IChunkSet secondSet = mock(IChunkSet.class);
			Future<?> first = fixture.onWorker(() -> fixture.call(firstSet, true, null));
			Future<?> second = fixture.onWorker(() -> fixture.call(secondSet, false, null));

			assertFalse(fixture.blocks.isCreateCopy());
			assertTrue(fixture.applied.isEmpty());
			fixture.drainMain();

			assertNull(first.get(5, TimeUnit.SECONDS));
			assertNull(second.get(5, TimeUnit.SECONDS));
			assertEquals(List.of(true, false), fixture.applied.stream().map(Applied::createCopy).toList());
			assertEquals(List.of(1, 2), fixture.applied.stream().map(Applied::copyKey).toList());
			assertSame(firstSet, fixture.applied.get(0).set());
			assertSame(secondSet, fixture.applied.get(1).set());
			assertTrue(fixture.applied.stream().allMatch(Applied::mainThread));
			assertNull(FaweThreadUtil.getCurrentExtent());
		}
	}

	@Test
	void delayedWorkerLoadTracksApplicationAndPreservesCapturedState() throws Exception {
		try (Fixture fixture = new Fixture()) {
			fixture.settings.QUEUE.ASYNC_CHUNK_LOAD_WRITE = true;
			CompletableFuture<Object> loading = new CompletableFuture<>();
			doReturn(loading).when(fixture.blocks).ensureLoaded(any());
			Extent workerExtent = mock(Extent.class);
			Extent mainExtent = mock(Extent.class);
			Future<?> initial = fixture.onWorker(() -> {
				FaweThreadUtil.setCurrentExtent(workerExtent);
				return fixture.call(mock(IChunkSet.class), true, null);
			});

			assertFalse(initial.isDone());
			assertTrue(fixture.mainTasks.isEmpty());
			fixture.blocks.lockCall();
			try {
				fixture.blocks.setCreateCopy(false);
			} finally {
				fixture.blocks.unlockCall();
			}

			fixture.onWorker(() -> loading.complete(fixture.chunk));
			assertTrue(fixture.backgroundTasks.isEmpty());
			Future<?> application = (Future<?>) initial.get(5, TimeUnit.SECONDS);
			assertFalse(application.isDone());
			assertTrue(fixture.applied.isEmpty());
			FaweThreadUtil.setCurrentExtent(mainExtent);
			fixture.drainMain();

			assertNull(application.get(5, TimeUnit.SECONDS));
			assertEquals(1, fixture.applied.size());
			assertTrue(fixture.applied.get(0).createCopy());
			assertEquals(1, fixture.applied.get(0).copyKey());
			assertSame(workerExtent, fixture.applied.get(0).extent());
			assertTrue(fixture.applied.get(0).mainThread());
			assertFalse(fixture.applied.get(0).forceLoadSections());
			assertSame(mainExtent, FaweThreadUtil.getCurrentExtent());
		}
	}

	@Test
	void delayedMainThreadLoadAppliesInlineAndRestoresExtent() throws Exception {
		try (Fixture fixture = new Fixture()) {
			CompletableFuture<Object> loading = new CompletableFuture<>();
			doReturn(loading).when(fixture.blocks).ensureLoaded(any());
			Extent workerExtent = mock(Extent.class);
			Extent mainExtent = mock(Extent.class);
			Future<?> result = fixture.onWorker(() -> {
				FaweThreadUtil.setCurrentExtent(workerExtent);
				return fixture.call(mock(IChunkSet.class), false, null);
			});

			assertFalse(result.isDone());
			FaweThreadUtil.setCurrentExtent(mainExtent);
			loading.complete(fixture.chunk);

			assertNull(result.get(5, TimeUnit.SECONDS));
			assertEquals(1, fixture.applied.size());
			assertTrue(fixture.applied.get(0).mainThread());
			assertSame(workerExtent, fixture.applied.get(0).extent());
			assertSame(mainExtent, FaweThreadUtil.getCurrentExtent());
			assertTrue(fixture.mainTasks.isEmpty());
			assertTrue(fixture.backgroundTasks.isEmpty());
		}
	}

	@Test
	void failedLoadCompletesSubmissionExceptionallyWithoutWriting() throws Exception {
		try (Fixture fixture = new Fixture()) {
			CompletableFuture<Object> loading = new CompletableFuture<>();
			doReturn(loading).when(fixture.blocks).ensureLoaded(any());
			Future<?> result = fixture.onWorker(() -> fixture.call(mock(IChunkSet.class), true, null));
			IllegalStateException failure = new IllegalStateException("Load failed");
			loading.completeExceptionally(failure);

			ExecutionException error = assertThrows(ExecutionException.class, () -> result.get(5, TimeUnit.SECONDS));
			assertSame(failure, error.getCause());
			assertTrue(fixture.applied.isEmpty());
			assertTrue(fixture.mainTasks.isEmpty());
			assertTrue(fixture.backgroundTasks.isEmpty());
			assertTrue(fixture.blocks.forceLoadSections);
		}
	}

	@Test
	void nestedFutureCompletesOnlyAfterFinalizerRunsOnce() throws Exception {
		try (Fixture fixture = new Fixture()) {
			AtomicInteger syncCalls = new AtomicInteger();
			AtomicInteger finalizerCalls = new AtomicInteger();
			doAnswer(invocation -> fixture.blocks.handleCallFinalizer(
					List.of(syncCalls::incrementAndGet), null, invocation.getArgument(1)
			)).when(fixture.blocks).internalCall(any(), any(), anyInt(), any(), any(), anyBoolean());
			Future<?> result = fixture.onWorker(() -> fixture.call(
					mock(IChunkSet.class), true, finalizerCalls::incrementAndGet
			));

			assertEquals(0, syncCalls.get());
			assertEquals(0, finalizerCalls.get());
			fixture.drainMain();
			assertEquals(1, syncCalls.get());
			assertEquals(0, finalizerCalls.get());
			Future<?> syncResult = (Future<?>) result.get(5, TimeUnit.SECONDS);
			Future<?> asyncResult = (Future<?>) syncResult.get(5, TimeUnit.SECONDS);
			assertFalse(asyncResult.isDone());
			fixture.onWorker(() -> {
				fixture.backgroundTasks.remove().run();
				return null;
			});

			assertNull(asyncResult.get(5, TimeUnit.SECONDS));
			assertSame(syncResult, result.get(5, TimeUnit.SECONDS));
			assertEquals(1, finalizerCalls.get());
			assertTrue(fixture.backgroundTasks.isEmpty());
		}
	}

	@Test
	void failedApplicationRestoresMainExtentAndSectionLoading() throws Exception {
		try (Fixture fixture = new Fixture()) {
			Extent mainExtent = mock(Extent.class);
			IllegalStateException failure = new IllegalStateException("Application failed");
			doAnswer(invocation -> {
				throw failure;
			}).when(fixture.blocks).internalCall(any(), any(), anyInt(), any(), any(), anyBoolean());
			Future<?> result = fixture.onWorker(() -> fixture.call(mock(IChunkSet.class), true, null));
			FaweThreadUtil.setCurrentExtent(mainExtent);
			fixture.drainMain();

			ExecutionException error = assertThrows(ExecutionException.class, () -> result.get(5, TimeUnit.SECONDS));
			assertSame(failure, error.getCause());
			assertSame(mainExtent, FaweThreadUtil.getCurrentExtent());
			assertTrue(fixture.blocks.forceLoadSections);
		}
	}

	private record Applied(
			IChunkSet set, Object chunk, int copyKey, boolean createCopy,
			boolean mainThread, boolean forceLoadSections, Extent extent
	) {
	}

	private static final class Fixture implements AutoCloseable {

		private final Thread mainThread = Thread.currentThread();
		private final Object chunk = new Object();
		private final Queue<FutureTask<?>> mainTasks = new ConcurrentLinkedQueue<>();
		private final Queue<FutureTask<?>> backgroundTasks = new ConcurrentLinkedQueue<>();
		private final List<Applied> applied = new ArrayList<>();
		private final Fawe fawe = mock(Fawe.class);
		private final QueueHandler queueHandler = mock(QueueHandler.class);
		private final Settings settings = mock(Settings.class);
		private final IQueueExtent owner = mock(IQueueExtent.class);
		private final AbstractBukkitGetBlocks<Object, Object> blocks = mock(
				AbstractBukkitGetBlocks.class,
				withSettings().useConstructor(new Object(), 0, 0, -64, 319).defaultAnswer(CALLS_REAL_METHODS)
		);
		private final StaticContext mainContext;

		private Fixture() throws Exception {
			settings.QUEUE = new Settings.QUEUE();
			settings.QUEUE.ASYNC_CHUNK_LOAD_WRITE = false;
			when(fawe.getQueueHandler()).thenReturn(queueHandler);
			doReturn(CompletableFuture.completedFuture(chunk)).when(blocks).ensureLoaded(any());
			doReturn(true).when(blocks).requiresMainThreadWrites();
			doAnswer(invocation -> {
				applied.add(new Applied(
						invocation.getArgument(0), invocation.getArgument(3), invocation.getArgument(2),
						invocation.getArgument(5), Thread.currentThread() == mainThread,
						blocks.forceLoadSections, FaweThreadUtil.getCurrentExtent()
				));
				return null;
			}).when(blocks).internalCall(any(), any(), anyInt(), any(), any(), anyBoolean());
			doAnswer(invocation -> {
				Callable<?> callable = invocation.getArgument(0);
				if (Thread.currentThread() == mainThread) {
					return CompletableFuture.completedFuture(callable.call());
				}
				FutureTask<?> task = new FutureTask<>(callable);
				mainTasks.add(task);
				return task;
			}).when(queueHandler).sync(any(Callable.class));
			doAnswer(invocation -> {
				FutureTask<?> task = new FutureTask<>((Callable<?>) invocation.getArgument(0));
				backgroundTasks.add(task);
				return task;
			}).when(owner).submitTaskUnchecked(any(Callable.class));
			doAnswer(invocation -> {
				FutureTask<Object> task = new FutureTask<>(invocation.getArgument(0), invocation.getArgument(1));
				backgroundTasks.add(task);
				return task;
			}).when(queueHandler).async(any(Runnable.class), any());
			mainContext = new StaticContext(this);
		}

		private Future<?> call(IChunkSet set, boolean createCopy, Runnable finalizer) {
			blocks.lockCall();
			try {
				blocks.setCreateCopy(createCopy);
				return blocks.call(owner, set, finalizer);
			} finally {
				blocks.unlockCall();
			}
		}

		private <T> T onWorker(Callable<T> callable) throws Exception {
			CompletableFuture<T> result = new CompletableFuture<>();
			Thread worker = new Thread(() -> {
				try (StaticContext ignored = new StaticContext(this)) {
					result.complete(callable.call());
				} catch (Throwable throwable) {
					result.completeExceptionally(throwable);
				} finally {
					FaweThreadUtil.clearCurrentExtent();
				}
			}, "FAWE chunk application test worker");
			worker.setDaemon(true);
			worker.start();
			try {
				return result.get(5, TimeUnit.SECONDS);
			} finally {
				worker.interrupt();
			}
		}

		private void drainMain() {
			FutureTask<?> task;
			while ((task = mainTasks.poll()) != null) {
				task.run();
			}
		}

		@Override
		public void close() {
			mainContext.close();
			FaweThreadUtil.clearCurrentExtent();
		}
	}

	private static final class StaticContext implements AutoCloseable {

		private final MockedStatic<Fawe> fawe = mockStatic(Fawe.class);
		private final MockedStatic<Settings> settings = mockStatic(Settings.class);
		private final MockedStatic<MemUtil> memory = mockStatic(MemUtil.class);

		private StaticContext(Fixture fixture) {
			fawe.when(Fawe::instance).thenReturn(fixture.fawe);
			fawe.when(Fawe::isMainThread).thenAnswer(invocation -> Thread.currentThread() == fixture.mainThread);
			settings.when(Settings::settings).thenReturn(fixture.settings);
			memory.when(MemUtil::shouldBeginSlow).thenReturn(false);
		}

		@Override
		public void close() {
			memory.close();
			settings.close();
			fawe.close();
		}
	}
}