/* Shared editor appearance. The native host owns the saved application theme. */
window.installEditorAppearance = function (editor) {
    if (editor.$appearance) return editor.$appearance;
    function updateSurface() {
        const dark=editor.container.classList.contains('ace_dark');
        document.documentElement.dataset.editorTheme=dark?'dark':'light';
        document.documentElement.style.colorScheme=dark?'dark':'light';
        const background=getComputedStyle(editor.container).backgroundColor;
        document.documentElement.style.backgroundColor=background;
        document.body.style.backgroundColor=background;
        document.body.style.color=getComputedStyle(editor.container).color;
    }
    const appearance={setDark:function(dark){
        editor.setTheme('ace/theme/'+(dark?'tomorrow_night':'textmate'));
    },status:function(){return {theme:editor.getTheme(),
        dark:editor.container.classList.contains('ace_dark'),
        background:getComputedStyle(editor.container).backgroundColor};}};
    editor.renderer.on('themeLoaded',updateSurface);
    editor.on('destroy',()=>editor.renderer.off('themeLoaded',updateSurface));
    editor.$appearance=appearance;
    window.EditorAppearance=appearance;
    try {
        if(window.EditorAppearanceBridge)appearance.setDark(EditorAppearanceBridge.isDark());
    } catch(error) { console.warn('Editor appearance preference unavailable',error); }
    updateSurface();
    return appearance;
};
