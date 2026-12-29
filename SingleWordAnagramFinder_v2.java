/*
Author: Christopher Weathers
Created: December 2026
Purpose: Non-recursive single-word anagram solver (v2) that indexes dictionary words by length and character sum
so only candidates matching both length and character sum are checked with canUnscramble.
License: Free for use, but please give algorithm credit to author.
*/

import java.io.*;
import java.util.*;

public class SingleWordAnagramFinder_v2 {

    private static final String WORDFILE = "words.txt";
    private HashMap<Integer, List<String>> mapDictionary;
    private Set<String> matches;

    public static void main(String[] args) {
        String sample = "angel";
        if (args.length > 0) {
            sample = args[0];
        }
        SingleWordAnagramFinder_v2 swf = new SingleWordAnagramFinder_v2();
        swf.findSingleWordAnagrams(sample.toLowerCase());
        swf.displayMatches();
    }

    public SingleWordAnagramFinder_v2() {
        this.mapDictionary = new HashMap<Integer, List<String>>();
        this.matches = new HashSet<String>();
        this.slurpMapDictionary();
    }

    protected void findSingleWordAnagrams(String inputWord) {
        if (inputWord == null || inputWord.isEmpty()) {
            return;
        }
        List<String> wordList = this.mapDictionary.get(buildKey(inputWord));
        if (wordList == null) {
            return;
        }
        for (String word : wordList) {
            if (inputWord.length() == word.length() && canUnscramble(inputWord, word)) {
                this.matches.add(word);
            }
        }
    }

    private static int buildKey(String word) {
        int sum = 0;
        for (int i = 0; i < word.length(); i++) {
            sum += word.charAt(i);
        }
        // Pack length into upper 16 bits and ASCII sum into lower 16 bits
        return (word.length() << 16) | sum;
    }

    private boolean canUnscramble(String candidateWord, String targetWord) {
        List<Character> letterPool = new ArrayList<Character>();
        for (char ch : candidateWord.toCharArray()) {
            letterPool.add(ch);
        }

        for (int i = 0; i < targetWord.length(); i++) {
            Character tmp = targetWord.charAt(i);
            if (!letterPool.contains(tmp)) {
                return false;
            } else {
                letterPool.remove(tmp);
            }
        }
        return true;
    }

    private void displayMatches() {
        System.out.println(this.matches.toString());
    }

    protected List<String> getMatches() {
        return new ArrayList<String>(this.matches);
    }

    private void slurpMapDictionary() {
    InputStream is = SingleWordAnagramFinder_v2.class.getResourceAsStream("/" + WORDFILE);
    if (is == null) {
        is = Thread.currentThread().getContextClassLoader().getResourceAsStream(WORDFILE);
    }
    if (is == null) {
        System.out.println("Resource not found on classpath: " + WORDFILE);
        return;
    }

    try (BufferedReader br = new BufferedReader(
            new InputStreamReader(is, java.nio.charset.StandardCharsets.UTF_8))) {
        String line;
        while ((line = br.readLine()) != null) {
            line = line.trim().toLowerCase();
            if (line.isEmpty()) {
                continue;
            }

            Integer key = buildKey(line);
            mapDictionary.computeIfAbsent(key, k -> new ArrayList<>()).add(line);
        }
    } catch (IOException e) {
        System.out.println(e.getMessage());
    }
}


    protected void clearMatches() {
        this.matches.clear();
    }
}
