/* Search the active Ace document and keep the native editor toolbar in sync. */
'use strict';

window.installEditorSearch = function (editor, hooks) {
    const Search = ace.require('ace/search').Search;
    const Range = ace.require('ace/range').Range;
    const matchLimit = 999;
    const panel = document.getElementById('editor-search');
    const field = name => document.getElementById('search-' + name);
    const query = field('query');
    const counter = field('count');
    const clearButton = field('clear');
    const previousButton = field('prev');
    const nextButton = field('next');
    const replaceToggle = field('toggle-replace');
    const replacementRow = field('replace-row');
    const replacement = field('replacement');
    const replaceOne = field('replace-one');
    const replaceAll = field('replace-all');
    const regex = field('regex');
    const matchCase = field('case');
    const wholeWord = field('word');
    let matches = [];
    let truncated = false;
    let invalid = false;
    let dirty = true;
    let refreshTimer;
    let jumpOnRefresh = false;

    const pressed = button => button.getAttribute('aria-pressed') === 'true';
    const options = () => ({
        needle: query.value,
        regExp: pressed(regex),
        caseSensitive: pressed(matchCase),
        wholeWord: pressed(wholeWord),
        wrap: true
    });

    function lowerBound(position) {
        let left = 0;
        let right = matches.length;
        while (left < right) {
            const middle = (left + right) >> 1;
            const start = matches[middle].start;
            if (start.row < position.row ||
                (start.row === position.row && start.column < position.column)) {
                left = middle + 1;
            } else {
                right = middle;
            }
        }
        return left;
    }

    function updateCounter() {
        if (panel.hidden || dirty) return;
        const canNavigate = matches.length > 0;
        previousButton.disabled = nextButton.disabled = !canNavigate;
        replaceOne.disabled = replaceAll.disabled = !canNavigate || editor.getReadOnly();
        counter.dataset.error = String(invalid);
        query.setAttribute('aria-invalid', String(invalid));
        if (invalid) {
            counter.textContent = '正则无效';
        } else if (!query.value) {
            counter.textContent = '';
        } else if (!canNavigate) {
            counter.textContent = '无匹配';
        } else {
            const range = editor.getSelectionRange();
            const index = lowerBound(range.start);
            const total = String(matches.length) + (truncated ? '+' : '');
            counter.textContent = matches[index]?.isEqual(range)
                ? (index + 1) + ' / ' + total
                : total + ' 项';
        }
    }

    function refresh() {
        clearTimeout(refreshTimer);
        const jump = jumpOnRefresh;
        jumpOnRefresh = false;
        if (panel.hidden || !dirty) return;
        dirty = false;
        matches = [];
        truncated = false;
        invalid = false;
        const settings = options();
        const scan = new Search();
        // Use the same iterator as Ace navigation, stopping once the count is capped.
        const iterator = scan.$matchIterator(editor.session, {
            ...settings, wrap: false, start: {row: 0, column: 0}
        });
        if (iterator) {
            iterator.forEach((startRow, startColumn, endRow, endColumn) => {
                if (matches.length === matchLimit) {
                    truncated = true;
                    return true;
                }
                matches.push(new Range(startRow, startColumn, endRow, endColumn));
                return false;
            });
        } else {
            invalid = settings.regExp && settings.needle.length > 0;
        }
        if (jump && matches.length) editor.find({...settings, skipCurrent: false});
        // The matching iterator mutates its regular expression's cursor.
        const highlight = scan.$assembleRegExp(settings) || null;
        editor.session.highlight(highlight);
        editor.renderer.updateBackMarkers();
        updateCounter();
    }

    function schedule(jump) {
        if (panel.hidden) return;
        dirty = true;
        jumpOnRefresh ||= jump;
        if (clearButton) clearButton.hidden = !query.value;
        clearTimeout(refreshTimer);
        refreshTimer = setTimeout(refresh, 90);
    }

    function navigate(backwards) {
        refresh();
        if (matches.length) {
            editor.find({...options(), backwards, skipCurrent: true});
            updateCounter();
        }
    }

    function setReplaceVisible(show) {
        const available = !editor.getReadOnly();
        replaceToggle.hidden = !available;
        if ((!show || !available) && document.activeElement === replacement) query.focus();
        replacementRow.hidden = !show || !available;
        replaceToggle.setAttribute('aria-expanded', String(!replacementRow.hidden));
    }

    function show(withReplacement) {
        if (!hooks.enabled()) return false;
        const wasHidden = panel.hidden;
        if (wasHidden && !query.value) {
            const selected = editor.getSelectedText();
            if (selected.length <= 200 && !/[\r\n]/.test(selected)) query.value = selected;
        }
        panel.hidden = false;
        setReplaceVisible(withReplacement);
        const target = withReplacement && !replacementRow.hidden && query.value ? replacement : query;
        target.focus();
        target.select();
        schedule(wasHidden && Boolean(query.value));
        refresh();
        if (wasHidden) hooks.visibility(true);
        hooks.keyboard();
        return true;
    }

    function close(restoreFocus) {
        if (panel.hidden) return false;
        clearTimeout(refreshTimer);
        jumpOnRefresh = false;
        matches = [];
        panel.hidden = true;
        editor.session.highlight(null);
        editor.renderer.updateBackMarkers();
        hooks.visibility(false);
        if (restoreFocus) editor.focus();
        return true;
    }

    function replaceMatches(all) {
        refresh();
        if (!matches.length || editor.getReadOnly()) return;
        const settings = options();
        let replacedOne = false;
        if (all) {
            editor.replaceAll(replacement.value, settings);
        } else {
            replacedOne = editor.replace(replacement.value, {
                ...settings, start: editor.getSelectionRange(), skipCurrent: false, backwards: false
            }) > 0;
        }
        schedule(false);
        refresh();
        if (replacedOne) navigate(false);
    }

    query.addEventListener('input', event => {
        if (!event.isComposing) schedule(true);
    });
    query.addEventListener('compositionend', () => schedule(true));
    clearButton?.addEventListener('click', () => {
        query.value = '';
        query.focus();
        schedule(false);
        refresh();
    });
    previousButton.addEventListener('click', () => navigate(true));
    nextButton.addEventListener('click', () => navigate(false));
    field('close').addEventListener('click', () => close(true));
    replaceToggle.addEventListener('click', () => setReplaceVisible(replacementRow.hidden));
    replaceOne.addEventListener('click', () => replaceMatches(false));
    replaceAll.addEventListener('click', () => replaceMatches(true));
    for (const button of [regex, matchCase, wholeWord]) {
        button.addEventListener('click', () => {
            button.setAttribute('aria-pressed', String(!pressed(button)));
            schedule(true);
            refresh();
        });
    }
    panel.addEventListener('pointerdown', event => {
        if (event.target.closest('button')) event.preventDefault();
    });
    panel.addEventListener('keydown', event => {
        if (event.isComposing || event.keyCode === 229) return;
        const modifier = event.ctrlKey || event.metaKey;
        const key = event.key.toLowerCase();
        if (key === 'escape') close(true);
        else if (key === 'f3' || (modifier && key === 'g')) navigate(event.shiftKey);
        else if (modifier && (key === 'f' || key === 'h')) show(key === 'h');
        else if (key === 'enter' && event.target === query) navigate(event.shiftKey);
        else if (key === 'enter' && event.target === replacement) replaceMatches(false);
        else return;
        event.preventDefault();
        event.stopPropagation();
    });
    editor.commands.addCommands([
        {name: 'find', bindKey: {win: 'Ctrl-F', mac: 'Command-F'}, readOnly: true,
            exec: () => show(false)},
        {name: 'replace', bindKey: {win: 'Ctrl-H', mac: 'Command-Option-F'}, readOnly: true,
            exec: () => show(true)},
        {name: 'findnext', bindKey: {win: 'F3|Ctrl-G', mac: 'F3|Command-G'}, readOnly: true,
            exec: () => panel.hidden ? show(false) : navigate(false)},
        {name: 'findprevious', bindKey: {win: 'Shift-F3|Ctrl-Shift-G', mac: 'Shift-F3|Command-Shift-G'},
            readOnly: true, exec: () => panel.hidden ? show(false) : navigate(true)}
    ]);
    editor.on('change', () => schedule(false));
    editor.on('changeSelection', updateCounter);
    return {show, close};
};
