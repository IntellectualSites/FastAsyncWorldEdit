package com.fastasyncworldedit.core.command.argument;

import com.google.common.collect.ImmutableSet;
import com.google.common.collect.Iterables;
import org.enginehub.piston.CommandParseResult;
import org.enginehub.piston.part.ArgAcceptingCommandFlag;
import org.enginehub.piston.part.CommandFlag;
import org.enginehub.piston.part.CommandPart;
import org.enginehub.piston.suggestion.DefaultSuggestionProvider;
import org.enginehub.piston.suggestion.Suggestion;
import org.enginehub.piston.suggestion.SuggestionProvider;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * A {@link SuggestionProvider} that delegates to {@link DefaultSuggestionProvider} and falls back
 * to suggesting remaining unmatched command flags when the cursor is at an empty argument position
 * and all positional arguments have already been satisfied.
 */
public final class FlagSuggestionProvider implements SuggestionProvider {

    private static final FlagSuggestionProvider INSTANCE = new FlagSuggestionProvider();

    private FlagSuggestionProvider() {
    }

    public static FlagSuggestionProvider getInstance() {
        return INSTANCE;
    }

    @Override
    public ImmutableSet<Suggestion> provideSuggestions(List<String> args, CommandParseResult parseResult) {
        ImmutableSet<Suggestion> defaults = DefaultSuggestionProvider.getInstance().provideSuggestions(args, parseResult);
        if (!defaults.isEmpty()) {
            return defaults;
        }
        if (args.isEmpty() || args.size() - parseResult.getBoundArguments().size() > 1) {
            return ImmutableSet.of();
        }
        String last = Iterables.getLast(args, "");
        if (!last.isEmpty() || args.contains("--")) {
            return ImmutableSet.of();
        }
        if (args.size() > 1 && isExpectingFlagValue(args.get(args.size() - 2), parseResult)) {
            return ImmutableSet.of();
        }
        Set<CommandPart> usedParts = parseResult.getBoundArguments().stream()
                .flatMap(binding -> binding.getParts().stream())
                .collect(Collectors.toSet());
        boolean hasUnboundPositionalPart = parseResult.getPrimaryCommand().getParts().stream()
                .anyMatch(part -> !(part instanceof CommandFlag) && !usedParts.contains(part));
        if (hasUnboundPositionalPart) {
            return ImmutableSet.of();
        }
        return parseResult.getPrimaryCommand().getParts().stream()
                .filter(CommandFlag.class::isInstance)
                .map(CommandFlag.class::cast)
                .filter(flag -> !usedParts.contains(flag))
                .map(flag -> Suggestion.builder()
                        .suggestion("-" + flag.getName())
                        .replacedArgument(args.size() - 1)
                        .build())
                .collect(ImmutableSet.toImmutableSet());
    }

    private static boolean isExpectingFlagValue(String previousToken, CommandParseResult parseResult) {
        if (!previousToken.startsWith("-") || previousToken.length() <= 1 || previousToken.equals("--")) {
            return false;
        }
        char lastFlag = previousToken.charAt(previousToken.length() - 1);
        return parseResult.getPrimaryCommand().getParts().stream()
                .filter(ArgAcceptingCommandFlag.class::isInstance)
                .map(ArgAcceptingCommandFlag.class::cast)
                .anyMatch(flag -> flag.getName() == lastFlag);
    }

}
