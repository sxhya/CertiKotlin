# Word Break

**Difficulty:** Medium
**Topics:** String, Dynamic Programming, Trie

## Statement

Given a string `s` and a dictionary of strings `wordDict`, return `true` if `s` can be segmented
into a sequence of one or more dictionary words separated at the right boundaries. The same
dictionary word may be reused multiple times in the segmentation.

## Constraints

- `1 <= s.length <= 300`
- `1 <= wordDict.size <= 1000`
- `1 <= wordDict[i].length <= 20`
- `s` and every word in `wordDict` consist of only lowercase English letters.
- All the strings in `wordDict` are distinct.

## Examples

1. `s = "leetcode", wordDict = ["leet", "code"]` -> `true` (`"leet" + "code"`).
2. `s = "applepenapple", wordDict = ["apple", "pen"]` -> `true` (`"apple" + "pen" + "apple"`, reusing
   `"apple"` twice).
3. `s = "catsandog", wordDict = ["cats", "dog", "sand", "and", "cat"]` -> `false` (no valid
   segmentation covers the whole string).
