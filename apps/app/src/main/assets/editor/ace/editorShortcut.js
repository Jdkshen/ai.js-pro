/* Shortcut-bar symbol insertion. Tapping a symbol inserts exactly that single
 * character through Ace's normal edit path: it replaces the selection, keeps
 * every surrounding character (including spaces) and leaves the cursor after
 * the new character. Do not add spaces around "/" based on neighbours: that
 * changed URLs, paths and operators and wrote more than the user tapped.
 * Adjacent "//" or "/*" becoming a comment is normal JavaScript; accidental
 * comment reports must be checked for double dispatch or cursor drift instead
 * of rewriting text. */
window.installEditorShortcut = function (editor) {
    function insertShortcut(symbol) {
        editor.insert(symbol);
    }
    return {insertShortcut: insertShortcut};
};
