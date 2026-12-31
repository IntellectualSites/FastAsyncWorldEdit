package com.fastasyncworldedit.core.command.argument;

import com.fastasyncworldedit.core.configuration.Settings;
import com.fastasyncworldedit.util.StubPlatform;
import com.sk89q.worldedit.LocalConfiguration;
import com.sk89q.worldedit.WorldEdit;
import com.sk89q.worldedit.command.HistoryCommands;
import com.sk89q.worldedit.command.HistorySubCommands;
import com.sk89q.worldedit.command.InsufficientArgumentsException;
import com.sk89q.worldedit.entity.Player;
import com.sk89q.worldedit.event.platform.CommandSuggestionEvent;
import com.sk89q.worldedit.event.platform.PlatformsRegisteredEvent;
import com.sk89q.worldedit.extension.platform.Actor;
import com.sk89q.worldedit.extension.platform.Capability;
import com.sk89q.worldedit.extension.platform.MultiUserPlatform;
import com.sk89q.worldedit.extension.platform.PlatformCommandManager;
import com.sk89q.worldedit.extension.platform.Preference;
import com.sk89q.worldedit.internal.command.CommandUtil;
import com.sk89q.worldedit.util.Identifiable;
import com.sk89q.worldedit.util.formatting.text.TranslatableComponent;
import com.sk89q.worldedit.util.test.ResourceLockKeys;
import com.sk89q.worldedit.world.World;
import org.enginehub.piston.CommandParseResult;
import org.enginehub.piston.converter.ConversionResult;
import org.enginehub.piston.inject.InjectedValueStore;
import org.enginehub.piston.inject.Key;
import org.enginehub.piston.inject.MapBackedValueStore;
import org.enginehub.piston.util.ValueProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.Collection;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@ResourceLock(ResourceLockKeys.WORLDEDIT_PLATFORM)
class HistoryCommandSuggestionTest {

    private static final UUID NOT_MY_FAULT_UUID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID ONE_LITE_FEATHER_UUID = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final UUID ALEX_UUID = UUID.fromString("33333333-3333-3333-3333-333333333333");
    private static final UUID OFFLINE_UUID = UUID.fromString("44444444-4444-4444-4444-444444444444");

    private TestMultiUserPlatform platform;
    private Player actor;

    @BeforeEach
    void setUp() {
        actor = stubPlayer("NotMyFault", NOT_MY_FAULT_UUID);
        Player oneLiteFeather = stubPlayer("OneLiteFeather", ONE_LITE_FEATHER_UUID);
        Player alex = stubPlayer("Alex", ALEX_UUID);

        platform = new TestMultiUserPlatform(List.of(actor, oneLiteFeather, alex));
        WorldEdit.getInstance().getPlatformManager().register(platform);
        WorldEdit.getInstance().getEventBus().post(new PlatformsRegisteredEvent());
    }

    @AfterEach
    void tearDown() {
        if (platform != null) {
            WorldEdit.getInstance().getPlatformManager().unregister(platform);
        }
    }

    private static Player stubPlayer(String name, UUID uuid) {
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "getUniqueId" -> uuid;
                    case "isPlayer" -> true;
                    case "hasPermission" -> true;
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "StubPlayer(" + name + ")";
                    default -> defaultReturnValue(method.getReturnType());
                }
        );
    }

    private static World stubWorld() {
        return (World) Proxy.newProxyInstance(
                World.class.getClassLoader(),
                new Class<?>[]{World.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName", "id" -> "world";
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "StubWorld";
                    default -> defaultReturnValue(method.getReturnType());
                }
        );
    }

    private static Object defaultReturnValue(Class<?> returnType) {
        if (returnType == boolean.class) {
            return false;
        }
        if (returnType == int.class) {
            return 0;
        }
        if (returnType == long.class) {
            return 0L;
        }
        if (returnType == double.class) {
            return 0.0;
        }
        if (returnType == float.class) {
            return 0.0f;
        }
        if (returnType == byte.class) {
            return (byte) 0;
        }
        if (returnType == short.class) {
            return (short) 0;
        }
        if (returnType == char.class) {
            return '\0';
        }
        return null;
    }

    private InjectedValueStore createContext(boolean isSuggestion) {
        InjectedValueStore store = MapBackedValueStore.create();
        store.injectValue(Key.of(Actor.class), ValueProvider.constant(actor));
        store.injectValue(Key.of(boolean.class), ValueProvider.constant(isSuggestion));
        return store;
    }

    private List<String> suggest(String buffer) {
        CommandSuggestionEvent event = new CommandSuggestionEvent(actor, buffer);
        WorldEdit.getInstance().getPlatformManager().getPlatformCommandManager().handleCommandSuggestion(event);
        return CommandUtil.fixSuggestions(buffer, event.getSuggestions());
    }

    @Test
    void converterSkipsOfflineLookupDuringSuggestions() {
        AtomicInteger offlineCalls = new AtomicInteger();
        UUIDConverter converter = new UUIDConverter(WorldEdit.getInstance(), name -> {
            offlineCalls.incrementAndGet();
            throw new AssertionError("Offline UUID lookup must not run during tab completion for: " + name);
        });

        InjectedValueStore suggestionCtx = createContext(true);

        // Partial player name (exact issue #3303 repro: "NotMyFaul")
        assertFalse(converter.convert("NotMyFaul", suggestionCtx).isSuccessful());
        // Empty input right after trailing space
        assertFalse(converter.convert("", suggestionCtx).isSuccessful());
        // Completely unknown name
        assertFalse(converter.convert("UnknownPlayer", suggestionCtx).isSuccessful());
        // Incomplete UUID (> 16 chars)
        assertFalse(converter.convert("11111111-1111-1111", suggestionCtx).isSuccessful());
        // Exact online player resolves from connected users without offline lookup
        ConversionResult<UUID> onlineResult = converter.convert("NotMyFault", suggestionCtx);
        assertTrue(onlineResult.isSuccessful());
        assertEquals(NOT_MY_FAULT_UUID, onlineResult.get().iterator().next());
        // Keywords and valid UUIDs resolve without offline lookup
        assertEquals(NOT_MY_FAULT_UUID, converter.convert("me", suggestionCtx).get().iterator().next());
        assertEquals(Identifiable.EVERYONE, converter.convert("*", suggestionCtx).get().iterator().next());
        assertEquals(Identifiable.CONSOLE, converter.convert("console", suggestionCtx).get().iterator().next());
        assertEquals(Identifiable.CONSOLE, converter.convert("SERVER", suggestionCtx).get().iterator().next());
        assertEquals(OFFLINE_UUID, converter.convert(OFFLINE_UUID.toString(), suggestionCtx).get().iterator().next());

        assertEquals(0, offlineCalls.get());
    }

    @Test
    void converterUsesOfflineLookupOnCommandExecution() {
        AtomicInteger offlineCalls = new AtomicInteger();
        UUIDConverter converter = new UUIDConverter(WorldEdit.getInstance(), name -> {
            offlineCalls.incrementAndGet();
            return "OfflineUser".equals(name) ? OFFLINE_UUID : null;
        });

        InjectedValueStore executionCtx = createContext(false);

        // Online player should still resolve from connected users without offline lookup
        ConversionResult<UUID> onlineResult = converter.convert("OneLiteFeather", executionCtx);
        assertTrue(onlineResult.isSuccessful());
        assertEquals(ONE_LITE_FEATHER_UUID, onlineResult.get().iterator().next());
        assertEquals(0, offlineCalls.get());

        // Offline player resolves via offline lookup during execution
        ConversionResult<UUID> offlineResult = converter.convert("OfflineUser", executionCtx);
        assertTrue(offlineResult.isSuccessful());
        assertEquals(OFFLINE_UUID, offlineResult.get().iterator().next());
        assertEquals(1, offlineCalls.get());

        // Unknown offline player fails cleanly
        assertFalse(converter.convert("NobodyHere", executionCtx).isSuccessful());
        assertEquals(2, offlineCalls.get());

        // Empty input fails cleanly without calling offline lookup
        assertFalse(converter.convert("", executionCtx).isSuccessful());
        assertEquals(2, offlineCalls.get());
    }

    @Test
    void historyListCompletionDoesNotThrowAndSuggestsPlayers() {
        List<String> subCommands = suggest("//history ");
        assertTrue(subCommands.containsAll(List.of("restore", "rollback", "import", "info", "find", "distr", "list", "clear")));

        List<String> allSuggestions = suggest("//history list ");
        assertTrue(allSuggestions.containsAll(List.of("NotMyFault", "OneLiteFeather", "Alex", "me", "*", "console")));

        // Exact issue #3303 scenario: typing partial username before pressing Enter
        assertEquals(List.of("NotMyFault"), suggest("//history list NotMyFaul"));
        assertEquals(List.of("NotMyFault"), suggest("//history list notmyfaul"));
        assertEquals(List.of("NotMyFault"), suggest("//frb list NotMyFaul"));
        assertEquals(List.of("OneLiteFeather"), suggest("//history list OneLite"));
        assertEquals(List.of(), suggest("//history list NonExistentName"));
        assertEquals(List.of("-p"), suggest("//history list NotMyFault "));
        assertEquals(List.of("-p"), suggest("//history list -"));
        assertEquals(List.of("NotMyFault"), suggest("//history list -p 1 NotMyFaul"));
        assertEquals(List.of(), suggest("//history list -p 1 NotMyFault "));
        assertEquals(List.of(), suggest("//history import "));
        assertEquals(List.of(), suggest("//history clear "));
    }

    @Test
    void historyInfoAndDistrSuggestPlayersOnlyForPlayerArgument() {
        assertEquals(List.of("NotMyFault"), suggest("//history info NotMyFaul"));
        assertEquals(List.of("NotMyFault"), suggest("//history summary NotMyFaul"));
        assertEquals(List.of(), suggest("//history info NotMyFault "));

        assertEquals(List.of("NotMyFault"), suggest("//history distr NotMyFaul"));
        assertEquals(List.of(), suggest("//history distr NotMyFault "));
        assertEquals(List.of("-p"), suggest("//history distr NotMyFault 0 "));
    }

    @Test
    void historyFlagSubCommandsSuggestFlagsAndUsers() {
        List<String> findFlags = suggest("//history find ");
        assertEquals(4, findFlags.size());
        assertTrue(findFlags.containsAll(List.of("-u", "-r", "-t", "-p")));

        List<String> nearFlags = suggest("//history near ");
        assertEquals(4, nearFlags.size());
        assertTrue(nearFlags.containsAll(List.of("-u", "-r", "-t", "-p")));

        List<String> frbFindFlags = suggest("//frb find ");
        assertEquals(4, frbFindFlags.size());
        assertTrue(frbFindFlags.containsAll(List.of("-u", "-r", "-t", "-p")));

        List<String> findDashFlags = suggest("//history find -");
        assertEquals(4, findDashFlags.size());
        assertTrue(findDashFlags.containsAll(List.of("-u", "-r", "-t", "-p")));

        List<String> findUserAll = suggest("//history find -u ");
        assertTrue(findUserAll.containsAll(List.of("NotMyFault", "OneLiteFeather", "Alex", "me", "*", "console")));
        assertEquals(List.of("NotMyFault"), suggest("//history find -u NotMyFaul"));

        List<String> remainingAfterUser = suggest("//history find -u NotMyFault ");
        assertEquals(3, remainingAfterUser.size());
        assertTrue(remainingAfterUser.containsAll(List.of("-r", "-t", "-p")));

        // Waiting for -r or -t value should not suggest flags
        assertEquals(List.of(), suggest("//history find -r "));
        assertEquals(List.of(), suggest("//history find -t "));
        List<String> remainingAfterRadius = suggest("//history find -r 10 ");
        assertEquals(3, remainingAfterRadius.size());
        assertTrue(remainingAfterRadius.containsAll(List.of("-u", "-t", "-p")));

        // Once all flags are used or -- disables flag parsing, no more flags should be suggested
        assertEquals(List.of(), suggest("//history find -u NotMyFault -r 10 -t 5m -p 1 "));
        assertEquals(List.of(), suggest("//history find -- "));

        // Invalid positional argument on //history find should not suggest anything
        assertEquals(List.of(), suggest("//history find OneLiteFeather"));

        // Rollback and restore also suggest flags and player names
        List<String> rollbackFlags = suggest("//history rollback ");
        assertEquals(4, rollbackFlags.size());
        assertTrue(rollbackFlags.containsAll(List.of("-u", "-r", "-t", "-f")));

        // After boolean switch -f, remaining flags should still be suggested; combined -fu suggests users
        List<String> rollbackAfterSwitch = suggest("//history rollback -f ");
        assertEquals(3, rollbackAfterSwitch.size());
        assertTrue(rollbackAfterSwitch.containsAll(List.of("-u", "-r", "-t")));
        assertEquals(List.of("NotMyFault"), suggest("//history rollback -fu NotMyFaul"));

        assertEquals(List.of("NotMyFault"), suggest("//history rollback -u NotMyFaul"));
        assertEquals(List.of("NotMyFault"), suggest("//history restore -u NotMyFaul"));

        List<String> restoreFlags = suggest("//history restore ");
        assertEquals(3, restoreFlags.size());
        assertTrue(restoreFlags.containsAll(List.of("-u", "-r", "-t")));
    }

    @Test
    void historyListDefaultsPlayerToMeWhenOmitted() {
        PlatformCommandManager pcm = WorldEdit.getInstance().getPlatformManager().getPlatformCommandManager();
        InjectedValueStore ctx = createContext(false);
        CommandParseResult result = pcm.getCommandManager().parse(ctx, List.of("/history", "list"));
        assertEquals("list", result.getPrimaryCommand().getName());
    }

    @Test
    void historyFindWithNoArgumentsReportsSyntaxUsageInsteadOfInvalidUser() {
        boolean prevUseDb = Settings.settings().HISTORY.USE_DATABASE;
        Settings.settings().HISTORY.USE_DATABASE = true;
        try {
            HistorySubCommands subCommands = new HistorySubCommands(new HistoryCommands(WorldEdit.getInstance()));
            InsufficientArgumentsException ex = assertThrows(
                    InsufficientArgumentsException.class,
                    () -> subCommands.find(actor, stubWorld(), null, () -> "/history find",
                            null, 0, 0L, null)
            );
            TranslatableComponent component = assertInstanceOf(TranslatableComponent.class, ex.getRichMessage());
            assertEquals("fawe.error.command.syntax", component.key());
        } finally {
            Settings.settings().HISTORY.USE_DATABASE = prevUseDb;
        }
    }

    private static final class TestMultiUserPlatform extends StubPlatform implements MultiUserPlatform {

        private final Collection<Actor> users;
        private final LocalConfiguration configuration = new LocalConfiguration() {
            @Override
            public void load() {
            }

            @Override
            public Path getWorkingDirectoryPath() {
                return Path.of(".");
            }
        };

        private TestMultiUserPlatform(Collection<Actor> users) {
            this.users = users;
        }

        @Override
        public Collection<Actor> getConnectedUsers() {
            return users;
        }

        @Override
        public LocalConfiguration getConfiguration() {
            return configuration;
        }

        @Override
        public Map<Capability, Preference> getCapabilities() {
            Map<Capability, Preference> capabilities = new EnumMap<>(super.getCapabilities());
            capabilities.put(Capability.CONFIGURATION, Preference.PREFERRED);
            capabilities.put(Capability.USER_COMMANDS, Preference.PREFERRED);
            return capabilities;
        }

    }

}
