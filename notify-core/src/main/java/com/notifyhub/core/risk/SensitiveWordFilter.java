package com.notifyhub.core.risk;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 基于前缀树（Trie）构建的 DFA 敏感词过滤器。
 *
 * <p>启动时加载词库一次性构建状态机，单次扫描正文即可命中最左侧敏感词，
 * 复杂度约为 O(N × 最长词长)，与词库规模基本无关。</p>
 */
@Slf4j
@Component
public class SensitiveWordFilter {

    private final Resource wordsResource;
    private final TrieNode root = new TrieNode();
    private final Set<String> loadedWords = new LinkedHashSet<>();

    public SensitiveWordFilter(@Value("${notify.sensitive.words-location:classpath:sensitive-words.txt}") Resource wordsResource) {
        this.wordsResource = wordsResource;
    }

    /**
     * 启动时加载词库并构建前缀树。
     */
    @PostConstruct
    void loadWords() {
        if (wordsResource == null || !wordsResource.exists()) {
            log.warn("敏感词词库不存在，敏感词过滤将不生效: {}", wordsResource);
            return;
        }
        int loaded = 0;
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(wordsResource.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String word = line.trim();
                if (word.isEmpty() || word.startsWith("#")) {
                    continue;
                }
                insert(word);
                loadedWords.add(word);
                loaded++;
            }
        } catch (IOException ex) {
            throw new IllegalStateException("加载敏感词词库失败: " + wordsResource, ex);
        }
        log.info("敏感词词库加载完成，共 {} 个词", loaded);
    }

    /**
     * 扫描正文，返回命中的首个敏感词；未命中返回 {@code null}。
     */
    public String firstHit(String text) {
        if (text == null || text.isEmpty()) {
            return null;
        }
        char[] chars = text.toCharArray();
        for (int start = 0; start < chars.length; start++) {
            TrieNode node = root;
            for (int end = start; end < chars.length; end++) {
                node = node.children.get(chars[end]);
                if (node == null) {
                    break;
                }
                if (node.endOfWord) {
                    return new String(chars, start, end - start + 1);
                }
            }
        }
        return null;
    }

    /**
     * 判断正文是否命中敏感词。
     */
    public boolean contains(String text) {
        return firstHit(text) != null;
    }

    /**
     * 返回只读敏感词词库列表（按加载顺序）。
     */
    public List<String> getWords() {
        return Collections.unmodifiableList(new ArrayList<>(loadedWords));
    }

    /**
     * 扫描正文并返回所有命中的敏感词及起止下标（用于管理台风控试测高亮）。
     */
    public List<WordHit> findHits(String text) {
        if (text == null || text.isEmpty()) {
            return List.of();
        }
        List<WordHit> hits = new ArrayList<>();
        char[] chars = text.toCharArray();
        int i = 0;
        while (i < chars.length) {
            TrieNode node = root;
            int matchedEnd = -1;
            for (int end = i; end < chars.length; end++) {
                node = node.children.get(chars[end]);
                if (node == null) {
                    break;
                }
                if (node.endOfWord) {
                    matchedEnd = end;
                }
            }
            if (matchedEnd >= i) {
                hits.add(new WordHit(new String(chars, i, matchedEnd - i + 1), i, matchedEnd + 1));
                i = matchedEnd + 1;
            } else {
                i++;
            }
        }
        return hits;
    }

    public record WordHit(String word, int start, int end) {
    }

    private void insert(String word) {
        TrieNode node = root;
        for (char c : word.toCharArray()) {
            node = node.children.computeIfAbsent(c, key -> new TrieNode());
        }
        node.endOfWord = true;
    }

    private static final class TrieNode {
        private final Map<Character, TrieNode> children = new HashMap<>();
        private boolean endOfWord;
    }
}
