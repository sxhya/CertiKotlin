# Edit Distance

**Difficulty:** Hard
**Topics:** String, Dynamic Programming

## Statement

Given two strings `word1` and `word2`, return the minimum number of single-character edits
required to turn `word1` into `word2`. The allowed edits are:

- Insert a character
- Delete a character
- Replace a character

## Constraints

- `0 <= word1.length, word2.length <= 500`
- `word1` and `word2` consist of lowercase English letters.

## Examples

1. `word1 = "horse", word2 = "ros"` -> `3`
   (`horse -> rorse` (replace 'h' with 'r') `-> rose` (delete 'r') `-> ros` (delete 'e')).
2. `word1 = "intention", word2 = "execution"` -> `5`.
3. `word1 = "", word2 = "abc"` -> `3` (three insertions).
