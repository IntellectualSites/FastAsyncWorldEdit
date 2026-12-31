package com.fastasyncworldedit.core.command.argument;

import com.fastasyncworldedit.core.Fawe;
import com.fastasyncworldedit.core.IFawe;
import com.fastasyncworldedit.core.configuration.Caption;
import com.sk89q.worldedit.WorldEdit;
import com.sk89q.worldedit.extension.input.InputParseException;
import com.sk89q.worldedit.extension.platform.Actor;
import com.sk89q.worldedit.extension.platform.Capability;
import com.sk89q.worldedit.extension.platform.MultiUserPlatform;
import com.sk89q.worldedit.extension.platform.NoCapablePlatformException;
import com.sk89q.worldedit.extension.platform.Platform;
import com.sk89q.worldedit.extension.platform.PlatformManager;
import com.sk89q.worldedit.util.Identifiable;
import com.sk89q.worldedit.util.formatting.text.Component;
import com.sk89q.worldedit.util.formatting.text.TextComponent;
import org.enginehub.piston.CommandManager;
import org.enginehub.piston.converter.ArgumentConverter;
import org.enginehub.piston.converter.ConversionResult;
import org.enginehub.piston.converter.FailedConversion;
import org.enginehub.piston.converter.SuccessfulConversion;
import org.enginehub.piston.inject.InjectedValueAccess;
import org.enginehub.piston.inject.Key;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Stream;

import static org.enginehub.piston.converter.SuggestionHelper.limitByPrefix;

/**
 * Converts player names, keywords ({@code me}, {@code *}, {@code console}, {@code server}),
 * or raw UUID strings into {@link UUID}s without performing blocking offline profile lookups
 * during tab completion.
 */
public class UUIDConverter implements ArgumentConverter<UUID> {

    private static final Component CHOICES = TextComponent.of("any player name or UUID");

    private final WorldEdit worldEdit;
    private final Function<String, UUID> offlineUuidLookup;

    public UUIDConverter(WorldEdit worldEdit) {
        this(worldEdit, name -> {
            IFawe platform = Fawe.platform();
            return platform != null ? platform.getUUID(name) : null;
        });
    }

    UUIDConverter(WorldEdit worldEdit, Function<String, UUID> offlineUuidLookup) {
        this.worldEdit = worldEdit;
        this.offlineUuidLookup = offlineUuidLookup;
    }

    public static void register(WorldEdit worldEdit, CommandManager commandManager) {
        commandManager.registerConverter(Key.of(UUID.class), new UUIDConverter(worldEdit));
    }

    @Override
    public Component describeAcceptableArguments() {
        return CHOICES;
    }

    private Stream<Actor> getConnectedUsers() {
        PlatformManager platformManager = worldEdit.getPlatformManager();
        if (platformManager.isInitialized()) {
            try {
                Platform platform = platformManager.queryCapability(Capability.USER_COMMANDS);
                if (platform instanceof MultiUserPlatform multiUserPlatform) {
                    return multiUserPlatform.getConnectedUsers().stream();
                }
            } catch (NoCapablePlatformException ignored) {
            }
        }
        return platformManager.getPlatforms().stream()
                .filter(MultiUserPlatform.class::isInstance)
                .map(MultiUserPlatform.class::cast)
                .flatMap(platform -> platform.getConnectedUsers().stream());
    }

    @Override
    public List<String> getSuggestions(String input, InjectedValueAccess context) {
        Stream<String> candidates = Stream.concat(
                getConnectedUsers()
                        .filter(Objects::nonNull)
                        .map(Actor::getName)
                        .filter(Objects::nonNull),
                Stream.of("me", "*", "console")
        ).distinct();
        return limitByPrefix(candidates, input);
    }

    @Override
    public ConversionResult<UUID> convert(String argument, InjectedValueAccess context) {
        boolean isSuggestion = context.injectedValue(Key.of(boolean.class)).orElse(false);
        if (argument == null || argument.isEmpty()) {
            return notFound("", isSuggestion);
        }
        if (argument.equals("me")) {
            Actor actor = context.injectedValue(Key.of(Actor.class)).orElse(null);
            if (actor == null) {
                return notFound(argument, isSuggestion);
            }
            return SuccessfulConversion.fromSingle(actor.getUniqueId());
        }
        if (argument.equals("*")) {
            return SuccessfulConversion.fromSingle(Identifiable.EVERYONE);
        }
        if (argument.equalsIgnoreCase("console") || argument.equalsIgnoreCase("server")) {
            return SuccessfulConversion.fromSingle(Identifiable.CONSOLE);
        }
        if (argument.length() > 16) {
            try {
                return SuccessfulConversion.fromSingle(UUID.fromString(argument));
            } catch (IllegalArgumentException e) {
                return notFound(argument, isSuggestion);
            }
        }
        UUID onlineUuid = getConnectedUsers()
                .filter(Objects::nonNull)
                .filter(user -> argument.equalsIgnoreCase(user.getName()))
                .map(Identifiable::getUniqueId)
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null);
        if (onlineUuid != null) {
            return SuccessfulConversion.fromSingle(onlineUuid);
        }
        if (isSuggestion) {
            return notFound(argument, true);
        }
        UUID uuid = offlineUuidLookup.apply(argument);
        if (uuid == null) {
            return notFound(argument, false);
        }
        return SuccessfulConversion.fromSingle(uuid);
    }

    private static FailedConversion<UUID> notFound(String argument, boolean isSuggestion) {
        if (isSuggestion) {
            return FailedConversion.from(new IllegalArgumentException("Player not found: " + argument));
        }
        return FailedConversion.from(new InputParseException(Caption.of(
                "fawe.error.player.not.found",
                TextComponent.of(argument)
        )));
    }

}
