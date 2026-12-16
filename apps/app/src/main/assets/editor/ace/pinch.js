/* Keep the editor, gutter and search bar at viewport size. Only Ace changes
 * the glyph metrics, so the visible rows also fill the screen mid-gesture. */
window.installEditorPinch = function (editor, changed, isActive = () => true) {
    let gesture = null, frame = null, previous = null, draining = false, destroyed = false;
    const distance = t => Math.hypot(t[0].clientX-t[1].clientX, t[0].clientY-t[1].clientY);
    const clamp = size => Math.max(8, Math.min(40, size));
    function setSize(size) {
        size = clamp(size);
        if (!Number.isFinite(size) || parseFloat(editor.getFontSize()) === size) return false;
        editor.setFontSize(size);
        return true;
    }
    // Ace normally renders immediately on font measurement but schedules scroll
    // changes for a later frame. Measure and position first, then paint once.
    function paintTogether(change, replaceRows = false) {
        const r = editor.renderer;
        if (r.$frozen || !r.freeze || !r.unfreeze || !r.updateFull) return change();
        // A font measurement forces layout even when Ace is frozen. The old
        // tokens will all be rebuilt by updateFull, so keep just that layer
        // out of layout until the synchronous replacement has finished.
        const style = replaceRows && r.$textLayer?.element?.style;
        const display = style && style.display;
        r.freeze();
        try {
            if (style) style.display = 'none';
            return change();
        }
        finally {
            try {
                r.unfreeze();
                r.updateFull(true);
            } finally {
                if (style) style.display = display;
            }
        }
    }
    function clear() {
        if (frame !== null) cancelAnimationFrame(frame);
        if (gesture?.pausedTokenizer && !destroyed && gesture.session === editor.session
                && gesture.pausedTokenizer === editor.session.bgTokenizer && isActive()) {
            // Resume from the previous token cache. start(0) discards it.
            gesture.pausedTokenizer.scheduleStart();
        }
        if (gesture?.preview) {
            gesture.preview.probe?.remove();
            for (const layer of gesture.preview.layers) {
                layer.style.transform = layer.transform;
                layer.style.transformOrigin = layer.origin;
                layer.style.willChange = layer.willChange;
            }
        }
        frame = null;
        gesture = previous = null;
    }
    function lockWrap(g) {
        const s = g.session;
        if (g.wrap || !s.getUseWrapMode()) return;
        const limit = s.getWrapLimit();
        if (limit > 1) {
            g.wrap = s.getWrapLimitRange();
            s.setWrapLimitRange(limit, limit);
        }
    }
    function restoreWrap(g) {
        if (!g.wrap) return;
        const r = editor.renderer;
        try {
            // In wrap mode Ace sizes the gutter from the document's total
            // line count. Publish its new width *before* unlocking wrapping.
            // Otherwise it rewraps every line twice, first at the old width.
            if (!destroyed && g.session === editor.session && r.layerConfig)
                r.$gutterLayer?.$updateGutterWidth?.(r.layerConfig);
        } finally {
            g.session.setWrapLimitRange(g.wrap.min, g.wrap.max);
        }
    }
    function cancel() {
        const g = gesture;
        clear();
        if (!g) return;
        if (g.session === editor.session && !destroyed) {
            paintTogether(() => {
                setSize(g.size);
                restoreWrap(g);
                editor.selection.setSelectionRange(g.range, g.backwards);
                g.session.setScrollTop(g.top);
                g.session.setScrollLeft(g.left);
            }, !!g.preview);
            if (changed) changed();
        } else {
            restoreWrap(g);
        }
    }
    function anchor(g) {
        const r = editor.renderer;
        const pos = r.textToScreenCoordinates(g.anchor.row, g.anchor.column);
        // Ace's conversion is relative to the renderer's painted scroll position.
        // The session may already have a newer scroll request pending.
        const top = r.scrollTop ?? g.session.getScrollTop();
        const left = r.scrollLeft ?? g.session.getScrollLeft();
        const dy = top + pos.pageY - g.y + g.offsetY * r.lineHeight;
        const dx = left + pos.pageX - g.x + g.offsetX * r.characterWidth;
        g.session.setScrollTop(Math.max(0, dy));
        g.session.setScrollLeft(Math.max(0, dx));
        return {x: g.x + Math.min(0, dx), y: g.y + Math.min(0, dy)};
    }
    // Line height is rounded by the WebView. Using the font-size ratio for both
    // axes can shift the last visible line by several rows on release. Measure
    // with an unobserved copy of Ace's hidden probe, never its live font node.
    function previewMetrics(p, r, size) {
        if (p.metrics.has(size)) return p.metrics.get(size);
        const metrics = r.$fontMetrics;
        if (!p.probe && metrics?.$measureNode?.parentNode && metrics.$measureSizes) {
            p.probe = metrics.$measureNode.cloneNode(true);
            metrics.$measureNode.parentNode.appendChild(p.probe);
        }
        if (p.probe) {
            p.probe.style.fontSize = size + 'px';
            const measured = metrics.$measureSizes(p.probe);
            if (measured) {
                p.metrics.set(size, measured);
                return measured;
            }
        }
        const factor = size / p.base;
        return {width: r.characterWidth * factor, height: r.lineHeight * factor};
    }
    // Rebuilding every visible token on each move stalls large documents.
    // Use the existing Ace layers, never the container. A shrink renders
    // enough real rows at a smaller font, then magnifies that full viewport.
    // Neither layer can ever get smaller than the space it needs to cover.
    function previewLarge(g) {
        const r = editor.renderer;
        let p = g.preview;
        if (!p) {
            const rect = editor.container.getBoundingClientRect();
            const layers = [r.scroller, r.$gutter].map(({style}) => {
                const saved = {style, transform:style.transform, origin:style.transformOrigin,
                    willChange:style.willChange};
                style.transformOrigin = '0 0';
                style.willChange = 'transform';
                return saved;
            });
            p = g.preview = {rect, layers, base:g.size, origin:g, gutter:r.scroller.offsetLeft,
                metrics:new Map([[g.size, {width:r.characterWidth, height:r.lineHeight}]])};
        }
        if (g.nextSize < p.base) {
            for (const layer of p.layers) layer.style.transform = layer.transform;
            // Avoid replacing a handful of very large lines with an entire
            // 8 px viewport on the first small movement. At most one extra
            // fill is needed if this gesture continues below 16 px.
            p.base = p.base > 24 && g.nextSize >= 16 ? 16 : 8;
            paintTogether(() => {
                lockWrap(g);
                setSize(p.base);
                p.origin = anchor(g);
            }, true);
            p.gutter = r.scroller.offsetLeft;
        }
        const target = previewMetrics(p, r, g.nextSize);
        const sx = Math.max(1, target.width / r.characterWidth);
        const sy = Math.max(1, target.height / r.lineHeight);
        const {left, top, width, height} = p.rect;
        // Gutter padding is fixed in CSS pixels, only its digits grow.
        const padding = r.$gutterLayer?.$padding;
        const fixed = padding ? padding.left + padding.right : 0;
        const extra = Math.max(0, p.gutter - fixed) * (sx - 1);
        const tx = g.x - left - p.gutter - (p.origin.x - left - p.gutter) * sx;
        const ty = g.y - top - (p.origin.y - top) * sy;
        const x = Math.min(extra, Math.max((width - p.gutter) * (1 - sx), tx));
        const y = Math.min(0, Math.max(height * (1 - sy), ty));
        const gx = p.gutter ? 1 + extra / p.gutter : 1;
        p.layers[0].style.transform = 'translate('+x+'px,'+y+'px) scale('+sx+','+sy+')';
        p.layers[1].style.transform = 'translateY('+y+'px) scale('+gx+','+sy+')';
    }
    function applyGesture() {
        frame = null;
        const g = gesture;
        if (destroyed || !g || g.session !== editor.session || g.nextSize === g.applied) return;
        const large = g.session.getLength?.() > 1000;
        if (large && editor.renderer.scroller && editor.renderer.$gutter) previewLarge(g);
        else paintTogether(() => {
            if (large) lockWrap(g);
            if (setSize(g.nextSize)) anchor(g);
        }, large);
        g.applied = g.nextSize;
    }
    function stop(event) { event.preventDefault(); event.stopImmediatePropagation(); }
    function start(event) {
        const t = event.touches;
        if (t.length === 1) draining = false;
        if (draining || gesture) { stop(event); return; }
        if (!editor.container.contains(event.target)) return;
        if (t.length === 1) {
            previous = {range: editor.getSelectionRange().clone(),
                backwards: editor.selection.isBackwards?.() ?? false};
            return;
        }
        if (t.length !== 2) return;
        // Let Ace see the second touchstart to cancel its long-press timer.
        event.preventDefault();
        const x = (t[0].clientX + t[1].clientX) / 2, y = (t[0].clientY + t[1].clientY) / 2;
        const size = parseFloat(editor.getFontSize()), r = editor.renderer;
        const point = r.screenToTextCoordinates(x, y);
        const pos = r.textToScreenCoordinates(point.row, point.column);
        gesture = {distance: Math.max(1, distance(t)), size, nextSize: size, applied: size,
            session: editor.session, top: editor.session.getScrollTop(), left: editor.session.getScrollLeft(),
            anchor: point, x, y, offsetX: (x-pos.pageX)/r.characterWidth, offsetY: (y-pos.pageY)/r.lineHeight,
            range: previous?.range || editor.getSelectionRange().clone(), backwards: previous?.backwards};
        // Ace's background tokenizer runs 20 ms batches on the WebView thread.
        // Visible lines still tokenize on demand during the gesture.
        const tokenizer = editor.session.bgTokenizer;
        if (tokenizer?.running && editor.session.getLength() > 1000) {
            tokenizer.stop();
            gesture.pausedTokenizer = tokenizer;
        }
        if (editor.completer) editor.completer.detach();
    }
    function move(event) {
        if (!gesture && !draining) return;
        stop(event); // Suppress the bundled legacy touch handler's body zoom.
        if (!gesture || event.touches.length !== 2) return;
        gesture.nextSize = clamp(Math.round(gesture.size * distance(event.touches) / gesture.distance * 2) / 2);
        if (frame === null && gesture.nextSize !== gesture.applied)
            frame = requestAnimationFrame(applyGesture);
    }
    function end(event) {
        const g = gesture;
        if (!g && !draining) { previous = null; return; }
        const cancelled = event.type === 'touchcancel';
        draining = !cancelled && event.touches.length > 0;
        // Commit on the first lift. Only pass the last touchend to Ace to
        // clear its zoom state, without generating a tap or moving the cursor.
        if (draining) stop(event); else event.preventDefault();
        if (!g) return;
        if (cancelled || g.session !== editor.session) { cancel(); return; }
        if (event.touches.length >= 2) return;
        clear();
        // Returning to the preview's base font already has the right rows.
        const needsSize = g.nextSize !== (g.preview ? g.preview.base : g.applied);
        if (g.wrap || needsSize) {
            const large = g.session.getLength?.() > 1000;
            paintTogether(() => {
                editor.selection.setSelectionRange(g.range, g.backwards);
                if (large && needsSize) lockWrap(g);
                setSize(g.nextSize);
                restoreWrap(g);
                anchor(g);
            }, large && needsSize);
        } else {
            editor.selection.setSelectionRange(g.range, g.backwards);
        }
        if (changed) changed();
    }
    const options = {capture:true, passive:false};
    window.addEventListener('touchstart',start,options);
    window.addEventListener('touchmove',move,options);
    window.addEventListener('touchend',end,options);
    window.addEventListener('touchcancel',end,options);
    function destroy() {
        if (destroyed) return;
        destroyed=true;cancel();
        window.removeEventListener('touchstart',start,true); window.removeEventListener('touchmove',move,true);
        window.removeEventListener('touchend',end,true); window.removeEventListener('touchcancel',end,true);
        editor.off('changeSession',cancel);editor.off('destroy',destroy);
    }
    editor.on('changeSession',cancel);editor.on('destroy',destroy);
    return {setFontSize:function(size){cancel();return setSize(size);},
        fontSize:()=>gesture?.nextSize ?? parseFloat(editor.getFontSize()), destroy:destroy};
};
