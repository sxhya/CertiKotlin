# Word Ladder

**Difficulty:** Hard
**Topics:** Graph, BFS, Hash Table, String
**Source:** https://leetcode.com/problems/word-ladder/

## Statement

Given two words `beginWord` and `endWord`, and a dictionary `wordList`, find the length of the
shortest transformation sequence from `beginWord` to `endWord`, where each step changes exactly one
letter and every intermediate word (including `endWord`, but not necessarily `beginWord`) must
appear in `wordList`. The length counts the number of words in the sequence, including both ends.
If no such sequence exists, return `0`.

## Constraints

- `1 <= beginWord.length <= 10`
- `endWord.length == beginWord.length`
- All words consist of lowercase English letters only.
- `beginWord != endWord`
- `1 <= wordList.length <= 5000`
- All words in `wordList` are unique.

## Examples

1. `beginWord = "hit"`, `endWord = "cog"`, `wordList = ["hot","dot","dog","lot","log","cog"]` ->
   `5`. One shortest path: `hit -> hot -> dot -> dog -> cog`.
2. `beginWord = "hit"`, `endWord = "cog"`, `wordList = ["hot","dot","dog","lot","log"]` -> `0`.
   `cog` is never in the dictionary, so it is unreachable regardless of path.
3. `beginWord = "hot"`, `endWord = "dog"`, `wordList = ["hot","dog"]` -> `0`. `hot` and `dog` differ
   in two letters and there is no intermediate word to bridge them.
