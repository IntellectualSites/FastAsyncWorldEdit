package com.sk89q.worldedit.bukkit.adapter.impl.fawe.v1_21_11;

import com.fastasyncworldedit.core.Fawe;
import com.sk89q.worldedit.bukkit.WorldEditPlugin;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.IdMap;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;

import java.lang.management.LockInfo;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReadWriteLock;

import static net.minecraft.core.registries.Registries.BIOME;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

@SuppressWarnings("unchecked")
class PaperweightGetBlocksLoadingTest {

	@Test
	void adapterRequiresMainThreadWrites() throws Exception {
		try (Fixture fixture = new Fixture()) {
			assertTrue(fixture.blocks.requiresMainThreadWrites());
		}
	}

	@Test
	void mainThreadPublishesChunkWithoutWaitingForPendingWorkerLoad() throws Exception {
		try (Fixture fixture = new Fixture()) {
			Worker<LevelChunk> reader = fixture.start(fixture.blocks::getChunk);
			assertTrue(fixture.loadingStarted.await(5, TimeUnit.SECONDS));
			LevelChunk loaded = mock(LevelChunk.class);
			fixture.faweStatic.when(Fawe::isMainThread).thenReturn(true);
			doAnswer(invocation -> CompletableFuture.completedFuture(loaded)).when(fixture.blocks).ensureLoaded(any());
			assertSame(loaded, fixture.blocks.getChunk());
			assertSame(loaded, reader.result().get(5, TimeUnit.SECONDS));
			assertFalse(fixture.source.isDone());
		}
	}

	@BeforeAll
	static void bootstrapRegistries() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void publicationWakesReaderAndIgnoresLateLoadCompletion(boolean failLateLoad) throws Exception {
		try (Fixture fixture = new Fixture()) {
			Worker<LevelChunk> reader = fixture.start(fixture.blocks::getChunk);
			assertTrue(fixture.loadingStarted.await(5, TimeUnit.SECONDS));
			assertFalse(reader.result().isDone());
			LevelChunk published = mock(LevelChunk.class);
			assertTrue(fixture.publish(published));

			assertSame(published, reader.result().get(5, TimeUnit.SECONDS));
			assertFalse(fixture.source.isDone());
			if (failLateLoad) {
				fixture.source.completeExceptionally(new IllegalStateException("Late load failed"));
			} else {
				fixture.source.complete(mock(LevelChunk.class));
			}
			assertSame(published, fixture.blocks.getChunk());
		}
	}

	@Test
	void sectionReaderWaitsForChunkWithoutHoldingSectionCacheLock() throws Exception {
		try (Fixture fixture = new Fixture()) {
			Worker<LevelChunkSection[]> reader = fixture.start(() -> fixture.blocks.getSections(false));
			assertTrue(fixture.loadingStarted.await(5, TimeUnit.SECONDS));
			ReadWriteLock sectionLock = fixture.sectionLock();
			boolean acquired = sectionLock.writeLock().tryLock(5, TimeUnit.SECONDS);
			assertTrue(acquired);
			if (acquired) {
				sectionLock.writeLock().unlock();
			}
			LevelChunk published = mock(LevelChunk.class);
			LevelChunkSection[] nativeSections = new LevelChunkSection[24];
			when(published.getSections()).thenReturn(nativeSections);
			fixture.publish(published);
			LevelChunkSection[] cachedSections = reader.result().get(5, TimeUnit.SECONDS);

			assertNotSame(nativeSections, cachedSections);
			assertArrayEquals(nativeSections, cachedSections);
			assertSame(cachedSections, fixture.blocks.getSections(false));
			assertFalse(fixture.source.isDone());
		}
	}

	@Test
	void trimWaitingForSectionMonitorDoesNotBlockChunkPublication() throws Exception {
		try (Fixture fixture = new Fixture()) {
			Worker<LevelChunk> reader = fixture.start(fixture.blocks::getChunk);
			assertTrue(fixture.loadingStarted.await(5, TimeUnit.SECONDS));
			Object sectionMonitor = fixture.blocks.sectionLocks[0];
			LevelChunk published = mock(LevelChunk.class);
			Worker<Boolean> trimming;
			synchronized (sectionMonitor) {
				trimming = fixture.start(() -> fixture.blocks.trim(true));
				awaitBlockedOn(trimming.thread(), sectionMonitor);
				Worker<Boolean> publication = fixture.start(() -> fixture.publish(published));

				assertTrue(publication.result().get(5, TimeUnit.SECONDS));
				assertSame(published, reader.result().get(5, TimeUnit.SECONDS));
				assertFalse(trimming.result().isDone());
			}

			assertTrue(trimming.result().get(5, TimeUnit.SECONDS));
			assertSame(published, fixture.blocks.getChunk());
		}
	}

	private static void awaitBlockedOn(Thread thread, Object monitor) {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
		while (System.nanoTime() < deadline) {
			ThreadInfo info = ManagementFactory.getThreadMXBean().getThreadInfo(thread.getId());
			LockInfo lock = info == null ? null : info.getLockInfo();
			if (info != null && info.getThreadState() == Thread.State.BLOCKED && lock != null
					&& lock.getIdentityHashCode() == System.identityHashCode(monitor)) {
				return;
			}
			LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
		}
		throw new AssertionError("Trim did not wait for the held section monitor");
	}

	private record Worker<T>(Thread thread, CompletableFuture<T> result) {
	}

	private static final class Fixture implements AutoCloseable {

		private final CompletableFuture<LevelChunk> source = new CompletableFuture<>();
		private final CountDownLatch loadingStarted = new CountDownLatch(1);
		private final List<Thread> workers = new ArrayList<>();
		private final MockedStatic<WorldEditPlugin> pluginStatic = mockStatic(WorldEditPlugin.class);
		private final MockedStatic<Fawe> faweStatic = mockStatic(Fawe.class);
		private final PaperweightGetBlocks blocks;
		private final Method publish;

		private Fixture() throws Exception {
			WorldEditPlugin plugin = mock(WorldEditPlugin.class);
			PaperweightFaweAdapter adapter = mock(PaperweightFaweAdapter.class);
			when(adapter.blockEntityToCompoundTag()).thenReturn(blockEntity -> null);
			when(plugin.getBukkitImplAdapter()).thenReturn(adapter);
			pluginStatic.when(WorldEditPlugin::getInstance).thenReturn(plugin);
			ServerLevel level = mock(ServerLevel.class);
			RegistryAccess registries = mock(RegistryAccess.class);
			Registry<Biome> biomes = mock(Registry.class);
			IdMap<Holder<Biome>> biomeIds = mock(IdMap.class);
			when(level.getMinY()).thenReturn(-64);
			when(level.getMaxY()).thenReturn(320);
			when(level.registryAccess()).thenReturn(registries);
			when(registries.lookupOrThrow(BIOME)).thenReturn(biomes);
			when(biomes.asHolderIdMap()).thenReturn(biomeIds);
			blocks = spy(new PaperweightGetBlocks(level, 0, 0));
			doAnswer(invocation -> {
				loadingStarted.countDown();
				return source;
			}).when(blocks).ensureLoaded(any());
			publish = PaperweightGetBlocks.class.getDeclaredMethod("publishChunk", LevelChunk.class);
			publish.setAccessible(true);
		}

		private boolean publish(LevelChunk chunk) throws Exception {
			return (boolean) publish.invoke(blocks, chunk);
		}

		private ReadWriteLock sectionLock() throws Exception {
			Field field = PaperweightGetBlocks.class.getDeclaredField("sectionLock");
			field.setAccessible(true);
			return (ReadWriteLock) field.get(blocks);
		}

		private <T> Worker<T> start(Callable<T> callable) {
			CompletableFuture<T> result = new CompletableFuture<>();
			Thread thread = new Thread(() -> {
				try (MockedStatic<Fawe> workerFawe = mockStatic(Fawe.class)) {
					result.complete(callable.call());
				} catch (Throwable throwable) {
					result.completeExceptionally(throwable);
				}
			}, "FAWE chunk loading test worker");
			thread.setDaemon(true);
			workers.add(thread);
			thread.start();
			return new Worker<>(thread, result);
		}

		@Override
		public void close() throws InterruptedException {
			source.cancel(true);
			for (Thread worker : workers) {
				worker.interrupt();
				worker.join(1000);
			}
			pluginStatic.close();
			faweStatic.close();
		}
	}
}