/*
Author: Christopher Weathers
Created: December 2026
Purpose: Non-recursive phrase anagram solver that finds both per-word anagrams (via SingleWordAnagramFinder_v2)
and cross-word phrase anagrams formed by pooling letters across all input words, using rare-letter anchor
exact-cover with iterative deepening.
License: Free for use, but please give algorithm credit to author.
*/

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

public class PhraseAnagramFinder {

    public static final int DEFAULT_MIN_WORD_LENGTH = 4;
    public static final int DEFAULT_RESULT_LIMIT = 100;
    public static final String DEFAULT_REQUIRED_WORD = "";
    public static final int UNLIMITED_RESULTS = 0;

    private static final String WORDFILE = "words.txt";
    private static final String DEFAULT_SAMPLE = "angel dogs elbow smile";
    private static final int MAX_DEAD_STATES = 500_000;

    private final SingleWordAnagramFinder_v2 singleWordFinder;
    private final List<DictionaryGroup> dictionaryGroups;

    public static void main(String[] args) {
        CliOptions options;
        try {
            options = parseArgs(args);
        } catch (IllegalArgumentException e) {
            System.err.println("Error: " + e.getMessage());
            printUsage();
            System.exit(1);
            return;
        }

        if (options.help) {
            printUsage();
            return;
        }

        PhraseAnagramFinder solver = new PhraseAnagramFinder();
        List<String> inputWords = tokenizeAlphaWords(options.inputPhrase);
        int totalLetters = 0;
        for (String w : inputWords) {
            totalLetters += w.length();
        }

        Map<String, List<String>> perWord = solver.findPerWordAnagrams(options.inputPhrase);
        SearchOutcome outcome = solver.solveInternal(
                options.inputPhrase,
                options.requiredWords,
                options.minWordLength,
                options.maxWords,
                options.resultLimit,
                options.grouped
        );

        System.out.println("Input: \"" + options.inputPhrase + "\" (" + totalLetters + " letters)");
        if (!options.requiredWords.isEmpty()) {
            int reqLetters = 0;
            for (String rw : options.requiredWords) {
                reqLetters += rw.length();
            }
            String reqJoined = String.join(" ", options.requiredWords);
            if (outcome.requiredSatisfied) {
                System.out.println("Required: \"" + reqJoined + "\" (" + reqLetters + " letters, "
                        + (totalLetters - reqLetters) + " remaining)");
            } else {
                System.out.println("Required: \"" + reqJoined + "\" (" + reqLetters
                        + " letters - cannot be formed from input letters)");
            }
        }
        System.out.println();

        System.out.println("Per-word anagrams:");
        if (perWord.isEmpty()) {
            System.out.println("  (none)");
        } else {
            for (Map.Entry<String, List<String>> entry : perWord.entrySet()) {
                System.out.println("  " + entry.getKey() + " -> " + entry.getValue());
            }
        }
        System.out.println();

        String modeLabel = options.grouped ? "Cross-word grouped phrase anagrams" : "Cross-word phrase anagrams";
        String countNote;
        if (!outcome.requiredSatisfied) {
            countNote = "0 found, required word(s) cannot be formed from input";
        } else if (outcome.limitReached) {
            countNote = "showing " + outcome.results.size() + ", limit reached";
        } else {
            countNote = outcome.results.size() + " found";
        }
        System.out.println(modeLabel + " (" + countNote + "):");
        if (outcome.results.isEmpty()) {
            System.out.println("  (none)");
        } else {
            for (String phrase : outcome.results) {
                System.out.println("  " + phrase);
            }
        }
    }

    public PhraseAnagramFinder() {
        this.singleWordFinder = createSingleWordFinder();
        this.dictionaryGroups = loadDictionaryGroups();
    }

    /**
     * Finds single-word anagrams for each whitespace-delimited word in {@code input}
     * by delegating to {@link SingleWordAnagramFinder_v2}.
     */
    public Map<String, List<String>> findPerWordAnagrams(String input) {
        Map<String, List<String>> results = new LinkedHashMap<>();
        List<String> words = tokenizeAlphaWords(input);
        for (String word : words) {
            if (results.containsKey(word)) {
                continue;
            }
            this.singleWordFinder.clearMatches();
            this.singleWordFinder.findSingleWordAnagrams(word);
            List<String> matches = this.singleWordFinder.getMatches();
            Collections.sort(matches);
            results.put(word, matches);
            this.singleWordFinder.clearMatches();
        }
        return results;
    }

    /**
     * Finds expanded cross-word phrase anagrams using default settings
     * ({@code DEFAULT_REQUIRED_WORD}, {@code minWordLength = 2}, unrestricted word count,
     * {@code resultLimit = 100}).
     */
    public List<String> findPhraseAnagrams(String input) {
        return findPhraseAnagrams(input, DEFAULT_REQUIRED_WORD, DEFAULT_MIN_WORD_LENGTH, 0, DEFAULT_RESULT_LIMIT);
    }

    /**
     * Finds expanded phrase anagrams where {@code required} word(s) are locked in first
     * and their letters are subtracted from {@code input} before solving the remainder
     * (empty or blank {@code required} is ignored).
     */
    public List<String> findPhraseAnagrams(String input, String required) {
        return findPhraseAnagrams(input, required, DEFAULT_MIN_WORD_LENGTH, 0, DEFAULT_RESULT_LIMIT);
    }

    /**
     * Finds expanded cross-word phrase anagrams using all pooled letters from {@code input},
     * excluding phrases whose WordGroup multiset matches the unmixed input words.
     *
     * @param input         whitespace-delimited input word(s)
     * @param minWordLength minimum candidate word length ({@code >= 1})
     * @param maxWords      maximum words per phrase ({@code <= 0} means automatic {@code totalLetters / minWordLength})
     * @param resultLimit   maximum phrases to return ({@code 0} means unlimited)
     */
    public List<String> findPhraseAnagrams(String input, int minWordLength, int maxWords, int resultLimit) {
        return solveInternal(
                input, Collections.<String>emptyList(), minWordLength, maxWords, resultLimit, false).results;
    }

    /**
     * Finds expanded phrase anagrams where {@code required} word(s) are locked in first
     * and their letters are subtracted from {@code input} before solving the remainder
     * (empty or blank {@code required} is ignored).
     */
    public List<String> findPhraseAnagrams(
            String input, String required, int minWordLength, int maxWords, int resultLimit) {
        return solveInternal(
                input, parseRequiredArg(required), minWordLength, maxWords, resultLimit, false).results;
    }

    /**
     * Finds compact grouped cross-word phrase anagrams (e.g. {@code [word1, word2] + [word3]})
     * using default settings ({@code DEFAULT_REQUIRED_WORD}, {@code minWordLength = 2},
     * unrestricted word count, {@code resultLimit = 100}).
     */
    public List<String> findGroupedPhraseAnagrams(String input) {
        return findGroupedPhraseAnagrams(
                input, DEFAULT_REQUIRED_WORD, DEFAULT_MIN_WORD_LENGTH, 0, DEFAULT_RESULT_LIMIT);
    }

    /**
     * Finds compact grouped phrase anagrams where {@code required} word(s) are locked in first
     * and their letters are subtracted from {@code input} before solving the remainder
     * (empty or blank {@code required} is ignored).
     */
    public List<String> findGroupedPhraseAnagrams(String input, String required) {
        return findGroupedPhraseAnagrams(input, required, DEFAULT_MIN_WORD_LENGTH, 0, DEFAULT_RESULT_LIMIT);
    }

    /**
     * Finds compact grouped cross-word phrase anagrams using all pooled letters from {@code input},
     * excluding any WordGroup multiset equal to the unmixed input words.
     */
    public List<String> findGroupedPhraseAnagrams(String input, int minWordLength, int maxWords, int resultLimit) {
        return solveInternal(
                input, Collections.<String>emptyList(), minWordLength, maxWords, resultLimit, true).results;
    }

    /**
     * Finds compact grouped phrase anagrams where {@code required} word(s) are locked in first
     * and their letters are subtracted from {@code input} before solving the remainder
     * (empty or blank {@code required} is ignored).
     */
    public List<String> findGroupedPhraseAnagrams(
            String input, String required, int minWordLength, int maxWords, int resultLimit) {
        return solveInternal(
                input, parseRequiredArg(required), minWordLength, maxWords, resultLimit, true).results;
    }

    private SearchOutcome solveInternal(
            String input,
            List<String> requiredWords,
            int minWordLength,
            int maxWords,
            int resultLimit,
            boolean grouped) {
        if (minWordLength < 1) {
            throw new IllegalArgumentException("minWordLength must be >= 1");
        }
        if (resultLimit < 0) {
            throw new IllegalArgumentException("resultLimit must be >= 0");
        }

        List<String> reqWords = (requiredWords == null)
                ? Collections.<String>emptyList()
                : requiredWords;

        List<String> inputWords = tokenizeAlphaWords(input);
        if (inputWords.isEmpty()) {
            return new SearchOutcome(Collections.<String>emptyList(), false, reqWords.isEmpty());
        }

        StringBuilder pooledBuilder = new StringBuilder();
        List<LetterInventory> inputInventories = new ArrayList<>(inputWords.size());
        for (String w : inputWords) {
            pooledBuilder.append(w);
            inputInventories.add(LetterInventory.fromWord(w));
        }

        LetterInventory pooledTarget = LetterInventory.fromWord(pooledBuilder.toString());
        String requiredPrefix = buildRequiredPrefix(reqWords, grouped);
        int effectiveRequestMaxWords = maxWords;
        final LetterInventory target;

        if (!reqWords.isEmpty()) {
            StringBuilder reqBuilder = new StringBuilder();
            for (String rw : reqWords) {
                reqBuilder.append(rw);
            }
            if (reqBuilder.length() > pooledTarget.length) {
                return new SearchOutcome(Collections.<String>emptyList(), false, false);
            }
            LetterInventory requiredInv = LetterInventory.fromWord(reqBuilder.toString());
            if (!pooledTarget.contains(requiredInv)) {
                return new SearchOutcome(Collections.<String>emptyList(), false, false);
            }

            int requiredCount = reqWords.size();
            if (maxWords > 0 && maxWords < requiredCount) {
                return new SearchOutcome(Collections.<String>emptyList(), false, true);
            }

            target = pooledTarget.subtract(requiredInv);
            if (target.length == 0) {
                List<String> singleMatch = Collections.singletonList(requiredPrefix);
                boolean hitLimit = resultLimit > 0 && singleMatch.size() >= resultLimit;
                return new SearchOutcome(singleMatch, hitLimit, true);
            }

            if (maxWords > 0) {
                effectiveRequestMaxWords = maxWords - requiredCount;
                if (effectiveRequestMaxWords <= 0) {
                    return new SearchOutcome(Collections.<String>emptyList(), false, true);
                }
            }
        } else {
            target = pooledTarget;
        }

        if (target.length < minWordLength) {
            return new SearchOutcome(Collections.<String>emptyList(), false, true);
        }

        // Step 1: Filter dictionary WordGroups against pooled target inventory and build exactLookup.
        List<WordGroup> candidates = new ArrayList<>();
        Map<LetterInventory, WordGroup> exactLookup = new HashMap<>();
        int maxCandidateLength = 0;
        int[] letterGroupFreq = new int[26];

        for (DictionaryGroup dictGroup : this.dictionaryGroups) {
            LetterInventory inv = dictGroup.inv;
            if (inv.length < minWordLength || !target.contains(inv)) {
                continue;
            }
            WordGroup wg = new WordGroup(inv, dictGroup.words);
            candidates.add(wg);
            exactLookup.put(inv, wg);
            if (inv.length > maxCandidateLength) {
                maxCandidateLength = inv.length;
            }
            int mask = inv.bitmask;
            while (mask != 0) {
                int c = Integer.numberOfTrailingZeros(mask);
                letterGroupFreq[c]++;
                mask &= (mask - 1);
            }
        }

        if (candidates.isEmpty()) {
            return new SearchOutcome(Collections.<String>emptyList(), false, true);
        }

        // Step 2: Rank distinct target letters rarest-first (0 .. K-1).
        int distinctCount = Integer.bitCount(target.bitmask);
        Integer[] presentLetters = new Integer[distinctCount];
        int pos = 0;
        for (int c = 0; c < 26; c++) {
            if (target.counts[c] > 0) {
                if (letterGroupFreq[c] == 0) {
                    // At least one letter in target appears in zero candidate words: exact cover impossible.
                    return new SearchOutcome(Collections.<String>emptyList(), false, true);
                }
                presentLetters[pos++] = c;
            }
        }

        Arrays.sort(presentLetters, new Comparator<Integer>() {
            @Override
            public int compare(Integer a, Integer b) {
                int cmp = Integer.compare(letterGroupFreq[a], letterGroupFreq[b]);
                if (cmp != 0) {
                    return cmp;
                }
                cmp = Integer.compare(target.counts[a], target.counts[b]);
                if (cmp != 0) {
                    return cmp;
                }
                return Integer.compare(a, b);
            }
        });

        int[] rankToLetter = new int[distinctCount];
        int[] letterToRank = new int[26];
        Arrays.fill(letterToRank, -1);
        for (int r = 0; r < distinctCount; r++) {
            int letter = presentLetters[r];
            rankToLetter[r] = letter;
            letterToRank[letter] = r;
        }

        // Step 3: Partition candidates into disjoint rare-letter anchor buckets.
        List<List<WordGroup>> buckets = new ArrayList<>(distinctCount);
        for (int r = 0; r < distinctCount; r++) {
            buckets.add(new ArrayList<WordGroup>());
        }

        for (WordGroup wg : candidates) {
            int minRank = distinctCount;
            int mask = wg.inv.bitmask;
            while (mask != 0) {
                int c = Integer.numberOfTrailingZeros(mask);
                int r = letterToRank[c];
                if (r < minRank) {
                    minRank = r;
                }
                mask &= (mask - 1);
            }
            wg.leadRank = minRank;
            buckets.get(minRank).add(wg);
        }

        Comparator<WordGroup> bucketOrder = new Comparator<WordGroup>() {
            @Override
            public int compare(WordGroup a, WordGroup b) {
                int cmp = Integer.compare(b.inv.length, a.inv.length);
                if (cmp != 0) {
                    return cmp;
                }
                return a.words.get(0).compareTo(b.words.get(0));
            }
        };

        for (int r = 0; r < distinctCount; r++) {
            List<WordGroup> bucket = buckets.get(r);
            Collections.sort(bucket, bucketOrder);
            for (int i = 0; i < bucket.size(); i++) {
                bucket.get(i).bucketIdx = i;
            }
        }

        // Build canonical WordGroup tuple of the unmixed input words when no --required word is locked in.
        WordGroup[] excludedInputTuple = reqWords.isEmpty()
                ? buildExcludedInputTuple(inputInventories, exactLookup)
                : null;

        // Step 4: Iterative deepening k = 1 .. effectiveMaxWords with an explicit SearchFrame[] stack.
        int maxPossibleWords = target.length / minWordLength;
        int effectiveMaxWords = (effectiveRequestMaxWords > 0)
                ? Math.min(effectiveRequestMaxWords, maxPossibleWords)
                : maxPossibleWords;

        List<String> output = new ArrayList<>();
        Set<DeadStateKey> deadStates = new HashSet<>();
        long totalRawExactCovers = 0L;
        boolean limitReached = false;

        for (int k = 1; k <= effectiveMaxWords && !limitReached; k++) {
            if (k * minWordLength > target.length) {
                break;
            }
            if (k * maxCandidateLength < target.length) {
                continue;
            }

            if (k == 1) {
                WordGroup single = exactLookup.get(target);
                if (single != null) {
                    totalRawExactCovers++;
                    WordGroup[] chosen = new WordGroup[]{single};
                    if (!matchesExcludedInput(chosen, excludedInputTuple)) {
                        limitReached = emitSolution(
                                chosen, requiredPrefix, grouped, resultLimit, output, bucketOrder);
                    }
                }
                continue;
            }

            if (!deadStates.isEmpty() && deadStates.contains(new DeadStateKey(target, k))) {
                continue;
            }

            List<WordGroup> rootBucket = buckets.get(0);
            if (rootBucket.isEmpty()) {
                continue;
            }
            if (rootBucket.get(0).inv.length + (k - 1) * maxCandidateLength < target.length) {
                continue;
            }

            WordGroup[] chosen = new WordGroup[k];
            SearchFrame[] stack = new SearchFrame[k];
            for (int i = 0; i < k; i++) {
                stack[i] = new SearchFrame();
            }

            int sp = 0;
            stack[0].init(
                    target,
                    k,
                    0,
                    0,
                    totalRawExactCovers,
                    target.length - (k - 1) * minWordLength,
                    target.length - (k - 1) * maxCandidateLength
            );

            while (sp >= 0 && !limitReached) {
                SearchFrame frame = stack[sp];
                List<WordGroup> bucket = buckets.get(frame.anchorRank);
                boolean pushedChild = false;

                while (frame.nextIdx < bucket.size()) {
                    int idx = frame.nextIdx++;
                    WordGroup group = bucket.get(idx);
                    int gLen = group.inv.length;

                    if (gLen > frame.maxAllowedLen) {
                        continue;
                    }
                    if (gLen < frame.minAllowedLen) {
                        frame.nextIdx = bucket.size();
                        break;
                    }
                    if (!frame.residual.contains(group.inv)) {
                        continue;
                    }

                    chosen[sp] = group;
                    LetterInventory nextResidual = frame.residual.subtract(group.inv);
                    int nextSlots = frame.slotsLeft - 1;

                    if (nextSlots == 1) {
                        WordGroup last = exactLookup.get(nextResidual);
                        if (last != null && (last.leadRank > frame.anchorRank || last.bucketIdx >= idx)) {
                            chosen[sp + 1] = last;
                            totalRawExactCovers++;
                            if (!matchesExcludedInput(chosen, excludedInputTuple)) {
                                limitReached = emitSolution(
                                        chosen, requiredPrefix, grouped, resultLimit, output, bucketOrder);
                                if (limitReached) {
                                    break;
                                }
                            }
                        }
                        continue;
                    }

                    int nextAnchorRank = frame.anchorRank;
                    while (nextResidual.counts[rankToLetter[nextAnchorRank]] == 0) {
                        nextAnchorRank++;
                    }
                    int nextMinIdx = (nextAnchorRank == frame.anchorRank) ? idx : 0;
                    List<WordGroup> nextBucket = buckets.get(nextAnchorRank);

                    if (nextMinIdx >= nextBucket.size()) {
                        continue;
                    }
                    if (nextBucket.get(nextMinIdx).inv.length + (nextSlots - 1) * maxCandidateLength
                            < nextResidual.length) {
                        continue;
                    }
                    if (!deadStates.isEmpty()
                            && deadStates.contains(new DeadStateKey(nextResidual, nextSlots))) {
                        continue;
                    }

                    sp++;
                    stack[sp].init(
                            nextResidual,
                            nextSlots,
                            nextAnchorRank,
                            nextMinIdx,
                            totalRawExactCovers,
                            nextResidual.length - (nextSlots - 1) * minWordLength,
                            nextResidual.length - (nextSlots - 1) * maxCandidateLength
                    );
                    pushedChild = true;
                    break;
                }

                if (!pushedChild && !limitReached) {
                    if (frame.minIdx == 0
                            && totalRawExactCovers == frame.rawHitsAtEntry
                            && deadStates.size() < MAX_DEAD_STATES) {
                        deadStates.add(new DeadStateKey(frame.residual, frame.slotsLeft));
                    }
                    sp--;
                }
            }
        }

        return new SearchOutcome(output, limitReached, true);
    }

    private static String buildRequiredPrefix(List<String> requiredWords, boolean grouped) {
        if (requiredWords == null || requiredWords.isEmpty()) {
            return "";
        }
        if (!grouped) {
            return String.join(" ", requiredWords);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < requiredWords.size(); i++) {
            if (i > 0) {
                sb.append(" + ");
            }
            sb.append('[').append(requiredWords.get(i)).append(']');
        }
        return sb.toString();
    }

    private static WordGroup[] buildExcludedInputTuple(
            List<LetterInventory> inputInventories,
            Map<LetterInventory, WordGroup> exactLookup) {
        if (inputInventories.isEmpty()) {
            return null;
        }
        WordGroup[] tuple = new WordGroup[inputInventories.size()];
        for (int i = 0; i < inputInventories.size(); i++) {
            WordGroup wg = exactLookup.get(inputInventories.get(i));
            if (wg == null) {
                return null;
            }
            tuple[i] = wg;
        }
        Arrays.sort(tuple, new Comparator<WordGroup>() {
            @Override
            public int compare(WordGroup a, WordGroup b) {
                int cmp = Integer.compare(a.leadRank, b.leadRank);
                if (cmp != 0) {
                    return cmp;
                }
                return Integer.compare(a.bucketIdx, b.bucketIdx);
            }
        });
        return tuple;
    }

    private static boolean matchesExcludedInput(WordGroup[] chosen, WordGroup[] excludedInputTuple) {
        if (excludedInputTuple == null || chosen.length != excludedInputTuple.length) {
            return false;
        }
        for (int i = 0; i < chosen.length; i++) {
            if (chosen[i] != excludedInputTuple[i]) {
                return false;
            }
        }
        return true;
    }

    /**
     * Emits a non-excluded WordGroup multiset in either grouped format or non-recursively expanded
     * phrase format, returning {@code true} if {@code resultLimit} has been reached.
     */
    private static boolean emitSolution(
            WordGroup[] chosen,
            String requiredPrefix,
            boolean grouped,
            int resultLimit,
            List<String> output,
            Comparator<WordGroup> displayOrder) {
        WordGroup[] displayGroups = Arrays.copyOf(chosen, chosen.length);
        Arrays.sort(displayGroups, displayOrder);

        if (grouped) {
            StringBuilder sb = new StringBuilder();
            if (!requiredPrefix.isEmpty()) {
                sb.append(requiredPrefix).append(" + ");
            }
            for (int i = 0; i < displayGroups.length; i++) {
                if (i > 0) {
                    sb.append(" + ");
                }
                sb.append(displayGroups[i].words);
            }
            output.add(sb.toString());
            return resultLimit > 0 && output.size() >= resultLimit;
        }

        // Non-recursive odometer expansion across displayGroups; when adjacent WordGroups are identical,
        // enforce non-decreasing word indices to prevent duplicate word-multiset permutations.
        int k = displayGroups.length;
        int[] wordIdx = new int[k];
        StringBuilder phraseBuilder = new StringBuilder();

        while (true) {
            phraseBuilder.setLength(0);
            if (!requiredPrefix.isEmpty()) {
                phraseBuilder.append(requiredPrefix).append(' ');
            }
            for (int i = 0; i < k; i++) {
                if (i > 0) {
                    phraseBuilder.append(' ');
                }
                phraseBuilder.append(displayGroups[i].words.get(wordIdx[i]));
            }
            output.add(phraseBuilder.toString());
            if (resultLimit > 0 && output.size() >= resultLimit) {
                return true;
            }

            int pos = k - 1;
            while (pos >= 0 && wordIdx[pos] + 1 >= displayGroups[pos].words.size()) {
                pos--;
            }
            if (pos < 0) {
                break;
            }
            wordIdx[pos]++;
            for (int q = pos + 1; q < k; q++) {
                wordIdx[q] = (displayGroups[q] == displayGroups[q - 1]) ? wordIdx[q - 1] : 0;
            }
        }
        return false;
    }

    private static List<String> tokenizeAlphaWords(String input) {
        if (input == null) {
            return Collections.emptyList();
        }
        String trimmed = input.trim();
        if (trimmed.isEmpty()) {
            return Collections.emptyList();
        }
        String[] rawTokens = trimmed.split("\\s+");
        List<String> words = new ArrayList<>(rawTokens.length);
        StringBuilder clean = new StringBuilder();
        for (String token : rawTokens) {
            clean.setLength(0);
            for (int i = 0; i < token.length(); i++) {
                char ch = Character.toLowerCase(token.charAt(i));
                if (ch >= 'a' && ch <= 'z') {
                    clean.append(ch);
                }
            }
            if (clean.length() > 0) {
                words.add(clean.toString());
            }
        }
        return words;
    }

    private static boolean isLowerAlpha(String s) {
        if (s.isEmpty()) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch < 'a' || ch > 'z') {
                return false;
            }
        }
        return true;
    }

    private static InputStream openWordsStream() throws IOException {
        InputStream is = PhraseAnagramFinder.class.getResourceAsStream("/" + WORDFILE);
        if (is == null) {
            ClassLoader cl = Thread.currentThread().getContextClassLoader();
            if (cl != null) {
                is = cl.getResourceAsStream(WORDFILE);
            }
        }
        if (is == null) {
            File file = new File(WORDFILE);
            if (file.isFile()) {
                is = new FileInputStream(file);
            }
        }
        return is;
    }

    private static List<DictionaryGroup> loadDictionaryGroups() {
        Map<LetterInventory, Set<String>> groupedMap = new LinkedHashMap<>();
        try (InputStream is = openWordsStream()) {
            if (is == null) {
                System.err.println("Dictionary not found on classpath or working directory: " + WORDFILE);
                return Collections.emptyList();
            }
            try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    String word = line.trim().toLowerCase(Locale.ROOT);
                    if (!isLowerAlpha(word)) {
                        continue;
                    }
                    LetterInventory inv = LetterInventory.fromWord(word);
                    groupedMap.computeIfAbsent(inv, k -> new TreeSet<>()).add(word);
                }
            }
        } catch (IOException e) {
            System.err.println("Failed reading " + WORDFILE + ": " + e.getMessage());
            return Collections.emptyList();
        }

        List<DictionaryGroup> groups = new ArrayList<>(groupedMap.size());
        for (Map.Entry<LetterInventory, Set<String>> entry : groupedMap.entrySet()) {
            groups.add(new DictionaryGroup(
                    entry.getKey(),
                    Collections.unmodifiableList(new ArrayList<>(entry.getValue()))
            ));
        }
        return groups;
    }

    private static SingleWordAnagramFinder_v2 createSingleWordFinder() {
        ClassLoader contextLoader = Thread.currentThread().getContextClassLoader();
        boolean onClasspath = SingleWordAnagramFinder_v2.class.getResource("/" + WORDFILE) != null
                || (contextLoader != null && contextLoader.getResource(WORDFILE) != null);
        if (onClasspath) {
            return new SingleWordAnagramFinder_v2();
        }
        File fallbackFile = new File(WORDFILE);
        if (fallbackFile.isFile()) {
            File parentDir = fallbackFile.getAbsoluteFile().getParentFile();
            if (parentDir != null) {
                try (URLClassLoader fileLoader = new URLClassLoader(
                        new URL[]{parentDir.toURI().toURL()}, contextLoader)) {
                    Thread.currentThread().setContextClassLoader(fileLoader);
                    try {
                        return new SingleWordAnagramFinder_v2();
                    } finally {
                        Thread.currentThread().setContextClassLoader(contextLoader);
                    }
                } catch (IOException ignored) {
                    // Fall through to default instantiation
                }
            }
        }
        return new SingleWordAnagramFinder_v2();
    }

    private static CliOptions parseArgs(String[] args) {
        boolean grouped = false;
        boolean help = false;
        boolean hasExplicitRequired = false;
        int limit = DEFAULT_RESULT_LIMIT;
        int minLen = DEFAULT_MIN_WORD_LENGTH;
        int maxWords = 0;
        List<String> requiredWords = new ArrayList<>();
        List<String> positional = new ArrayList<>();

        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if ("--help".equals(arg) || "-h".equals(arg)) {
                help = true;
            } else if ("--grouped".equals(arg)) {
                grouped = true;
            } else if ("--required".equals(arg)) {
                if (i + 1 >= args.length) {
                    throw new IllegalArgumentException("Missing value for --required");
                }
                hasExplicitRequired = true;
                List<String> parsed = parseRequiredArg(args[++i]);
                if (parsed.isEmpty()) {
                    requiredWords.clear();
                } else {
                    requiredWords.addAll(parsed);
                }
            } else if (arg.startsWith("--required=")) {
                hasExplicitRequired = true;
                List<String> parsed = parseRequiredArg(arg.substring("--required=".length()));
                if (parsed.isEmpty()) {
                    requiredWords.clear();
                } else {
                    requiredWords.addAll(parsed);
                }
            } else if ("--limit".equals(arg)) {
                if (i + 1 >= args.length) {
                    throw new IllegalArgumentException("Missing value for --limit");
                }
                limit = parseNonNegativeInt(args[++i], "--limit");
            } else if (arg.startsWith("--limit=")) {
                limit = parseNonNegativeInt(arg.substring("--limit=".length()), "--limit");
            } else if ("--min-len".equals(arg)) {
                if (i + 1 >= args.length) {
                    throw new IllegalArgumentException("Missing value for --min-len");
                }
                minLen = parsePositiveInt(args[++i], "--min-len");
            } else if (arg.startsWith("--min-len=")) {
                minLen = parsePositiveInt(arg.substring("--min-len=".length()), "--min-len");
            } else if ("--max-words".equals(arg)) {
                if (i + 1 >= args.length) {
                    throw new IllegalArgumentException("Missing value for --max-words");
                }
                maxWords = parsePositiveInt(args[++i], "--max-words");
            } else if (arg.startsWith("--max-words=")) {
                maxWords = parsePositiveInt(arg.substring("--max-words=".length()), "--max-words");
            } else if (arg.startsWith("--")) {
                throw new IllegalArgumentException("Unknown option: " + arg);
            } else {
                positional.add(arg);
            }
        }

        if (!hasExplicitRequired) {
            requiredWords.addAll(parseRequiredArg(DEFAULT_REQUIRED_WORD));
        }

        String inputPhrase = positional.isEmpty() ? DEFAULT_SAMPLE : String.join(" ", positional);
        return new CliOptions(
                inputPhrase,
                Collections.unmodifiableList(requiredWords),
                grouped,
                limit,
                minLen,
                maxWords,
                help
        );
    }

    private static List<String> parseRequiredArg(String raw) {
        if (raw == null) {
            return Collections.emptyList();
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return Collections.emptyList();
        }
        String[] tokens = trimmed.split("\\s+");
        List<String> result = new ArrayList<>(tokens.length);
        for (String token : tokens) {
            String lower = token.toLowerCase(Locale.ROOT);
            if (!isLowerAlpha(lower)) {
                throw new IllegalArgumentException(
                        "Invalid --required word (must contain only letters a-z): " + token);
            }
            result.add(lower);
        }
        return result;
    }

    private static int parseNonNegativeInt(String raw, String flag) {
        try {
            int val = Integer.parseInt(raw);
            if (val < 0) {
                throw new IllegalArgumentException(flag + " must be >= 0 (got " + raw + ")");
            }
            return val;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid integer for " + flag + ": " + raw);
        }
    }

    private static int parsePositiveInt(String raw, String flag) {
        try {
            int val = Integer.parseInt(raw);
            if (val < 1) {
                throw new IllegalArgumentException(flag + " must be >= 1 (got " + raw + ")");
            }
            return val;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid integer for " + flag + ": " + raw);
        }
    }

    private static void printUsage() {
        System.out.println("Usage: java PhraseAnagramFinder [options] [words...]");
        System.out.println("Options:");
        System.out.println(
                "  --required <word> Lock in word(s) first and solve remaining letters (default: \"\", ignored)");
        System.out.println("  --grouped         Output compact [word1, word2] + [word3] groups");
        System.out.println("  --limit <n>       Maximum results to emit (0 = unlimited, default: 100)");
        System.out.println("  --min-len <n>     Minimum word length in phrase anagrams (default: 2)");
        System.out.println("  --max-words <n>   Maximum number of words in a phrase anagram");
        System.out.println("  -h, --help        Show this help message");
    }

    static final class LetterInventory {
        private static final long[] LETTER_HASH = new long[26];

        static {
            long seed = 0x9E3779B97F4A7C15L;
            for (int i = 0; i < 26; i++) {
                seed += 0x9E3779B97F4A7C15L;
                long z = seed;
                z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
                z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
                z = z ^ (z >>> 31);
                LETTER_HASH[i] = z | 1L;
            }
        }

        final byte[] counts;
        final int length;
        final int bitmask;
        final long hash;

        private LetterInventory(byte[] counts, int length, int bitmask, long hash) {
            this.counts = counts;
            this.length = length;
            this.bitmask = bitmask;
            this.hash = hash;
        }

        static LetterInventory fromWord(String word) {
            int[] tempCounts = new int[26];
            for (int i = 0; i < word.length(); i++) {
                int idx = word.charAt(i) - 'a';
                tempCounts[idx]++;
                if (tempCounts[idx] > Byte.MAX_VALUE) {
                    throw new IllegalArgumentException(
                            "Input exceeds maximum per-letter count of " + Byte.MAX_VALUE);
                }
            }
            byte[] counts = new byte[26];
            int mask = 0;
            long hash = 0L;
            for (int i = 0; i < 26; i++) {
                int c = tempCounts[i];
                if (c > 0) {
                    counts[i] = (byte) c;
                    mask |= (1 << i);
                    hash += ((long) c) * LETTER_HASH[i];
                }
            }
            return new LetterInventory(counts, word.length(), mask, hash);
        }

        boolean contains(LetterInventory candidate) {
            if (candidate.length > this.length) {
                return false;
            }
            if ((candidate.bitmask & ~this.bitmask) != 0) {
                return false;
            }
            int mask = candidate.bitmask;
            while (mask != 0) {
                int c = Integer.numberOfTrailingZeros(mask);
                if (candidate.counts[c] > this.counts[c]) {
                    return false;
                }
                mask &= (mask - 1);
            }
            return true;
        }

        LetterInventory subtract(LetterInventory sub) {
            byte[] next = new byte[26];
            int nextMask = 0;
            int mask = this.bitmask;
            while (mask != 0) {
                int c = Integer.numberOfTrailingZeros(mask);
                int diff = this.counts[c] - sub.counts[c];
                if (diff > 0) {
                    next[c] = (byte) diff;
                    nextMask |= (1 << c);
                }
                mask &= (mask - 1);
            }
            return new LetterInventory(next, this.length - sub.length, nextMask, this.hash - sub.hash);
        }

        @Override
        public int hashCode() {
            return (int) (this.hash ^ (this.hash >>> 32));
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof LetterInventory)) {
                return false;
            }
            LetterInventory other = (LetterInventory) obj;
            return this.hash == other.hash
                    && this.length == other.length
                    && this.bitmask == other.bitmask
                    && Arrays.equals(this.counts, other.counts);
        }
    }

    private static final class DictionaryGroup {
        final LetterInventory inv;
        final List<String> words;

        DictionaryGroup(LetterInventory inv, List<String> words) {
            this.inv = inv;
            this.words = words;
        }
    }

    private static final class WordGroup {
        final LetterInventory inv;
        final List<String> words;
        int leadRank;
        int bucketIdx;

        WordGroup(LetterInventory inv, List<String> words) {
            this.inv = inv;
            this.words = words;
        }
    }

    private static final class SearchFrame {
        LetterInventory residual;
        int slotsLeft;
        int anchorRank;
        int minIdx;
        int nextIdx;
        long rawHitsAtEntry;
        int maxAllowedLen;
        int minAllowedLen;

        void init(
                LetterInventory residual,
                int slotsLeft,
                int anchorRank,
                int minIdx,
                long rawHitsAtEntry,
                int maxAllowedLen,
                int minAllowedLen) {
            this.residual = residual;
            this.slotsLeft = slotsLeft;
            this.anchorRank = anchorRank;
            this.minIdx = minIdx;
            this.nextIdx = minIdx;
            this.rawHitsAtEntry = rawHitsAtEntry;
            this.maxAllowedLen = maxAllowedLen;
            this.minAllowedLen = minAllowedLen;
        }
    }

    private static final class DeadStateKey {
        final LetterInventory residual;
        final int slotsLeft;
        final int cachedHash;

        DeadStateKey(LetterInventory residual, int slotsLeft) {
            this.residual = residual;
            this.slotsLeft = slotsLeft;
            this.cachedHash = residual.hashCode() * 31 + slotsLeft;
        }

        @Override
        public int hashCode() {
            return this.cachedHash;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof DeadStateKey)) {
                return false;
            }
            DeadStateKey other = (DeadStateKey) obj;
            return this.slotsLeft == other.slotsLeft && this.residual.equals(other.residual);
        }
    }

    private static final class SearchOutcome {
        final List<String> results;
        final boolean limitReached;
        final boolean requiredSatisfied;

        SearchOutcome(List<String> results, boolean limitReached, boolean requiredSatisfied) {
            this.results = results;
            this.limitReached = limitReached;
            this.requiredSatisfied = requiredSatisfied;
        }
    }

    private static final class CliOptions {
        final String inputPhrase;
        final List<String> requiredWords;
        final boolean grouped;
        final int resultLimit;
        final int minWordLength;
        final int maxWords;
        final boolean help;

        CliOptions(
                String inputPhrase,
                List<String> requiredWords,
                boolean grouped,
                int resultLimit,
                int minWordLength,
                int maxWords,
                boolean help) {
            this.inputPhrase = inputPhrase;
            this.requiredWords = requiredWords;
            this.grouped = grouped;
            this.resultLimit = resultLimit;
            this.minWordLength = minWordLength;
            this.maxWords = maxWords;
            this.help = help;
        }
    }
}
