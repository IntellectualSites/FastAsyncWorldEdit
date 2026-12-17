package com.fastasyncworldedit.core.queue.implementation;

import com.fastasyncworldedit.core.Fawe;
import com.fastasyncworldedit.core.queue.implementation.chunk.ChunkHolder;
import com.fastasyncworldedit.core.util.MemUtil;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.MockedStatic;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SingleThreadQueueExtentTest {

	private enum Submission {
		MAIN_THREAD,
		WORKER,
		LOW_MEMORY,
		QUEUE_OVERFLOW
	}

	@ParameterizedTest
	@EnumSource(Submission.class)
	void flushFollowsCompletedSubmissionToPendingChunkWork(Submission submission) throws Exception {
		try (MockedStatic<Fawe> fawe = mockStatic(Fawe.class);
				MockedStatic<MemUtil> memory = mockStatic(MemUtil.class)) {
			Fawe instance = mock(Fawe.class);
			QueueHandler handler = mock(QueueHandler.class);
			fawe.when(Fawe::instance).thenReturn(instance);
			fawe.when(Fawe::isMainThread).thenReturn(submission == Submission.MAIN_THREAD);
			when(instance.getQueueHandler()).thenReturn(handler);
			memory.when(MemUtil::isMemoryLimited).thenReturn(submission == Submission.LOW_MEMORY);

			SingleThreadQueueExtent queue = spy(new SingleThreadQueueExtent());
			ChunkHolder<?> chunk = mock(ChunkHolder.class);
			doReturn(chunk).doCallRealMethod().when(queue).create(false);
			Future<?> pending = mock(Future.class);
			Future<?> completed = CompletableFuture.completedFuture(pending);
			if (submission == Submission.MAIN_THREAD) {
				doReturn(completed).when(chunk).call();
			} else {
				doReturn(completed).when(handler).submit(chunk);
			}

			queue.getOrCreateChunk(0, 0);
			if (submission == Submission.QUEUE_OVERFLOW) {
				queue.setTargetSize(0);
				when(handler.isUnderutilized()).thenReturn(true);
				queue.getOrCreateChunk(1, 0);
				verify(handler).submit(chunk);
			}
			queue.flush();

			verify(pending).get();
			assertTrue(queue.isEmpty());
		}
	}

}