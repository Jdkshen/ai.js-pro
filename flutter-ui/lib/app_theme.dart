import 'package:flutter/material.dart';

import 'glass.dart';
import 'workspace_palette.dart';

/// One palette for the host's controls, including dialogs and nested routes.
class AppTheme {
  AppTheme._();

  static Color primaryFor(bool dark) => WorkspacePalette(dark).accent;
  static Color successFor(bool dark) => WorkspacePalette(dark).success;
  static Color warningFor(bool dark) => WorkspacePalette(dark).warning;

  static Color actionBackground(BuildContext context, {bool enabled = true}) {
    final scheme = Theme.of(context).colorScheme;
    return enabled ? scheme.primary : scheme.onSurface.withValues(alpha: .12);
  }

  static Color actionForeground(BuildContext context, {bool enabled = true}) {
    final scheme = Theme.of(context).colorScheme;
    return enabled ? scheme.onPrimary : scheme.onSurface.withValues(alpha: .38);
  }

  static ThemeData create(bool dark) {
    final palette = WorkspacePalette(dark);
    final glassPanel = palette.panel;
    final ink = palette.ink;
    final muted = palette.muted;
    final scheme = ColorScheme.fromSeed(
      seedColor: const WorkspacePalette(false).accent,
      brightness: dark ? Brightness.dark : Brightness.light,
    ).copyWith(
      primary: palette.accent,
      onPrimary: palette.onAccent,
      secondary: palette.accent,
      onSecondary: palette.onAccent,
      tertiary: dark ? const Color(0xffadcaff) : const Color(0xff395885),
      onTertiary: dark ? const Color(0xff112e4b) : Colors.white,
      tertiaryContainer: dark ? const Color(0xff243553) : const Color(0xffe4edff),
      onTertiaryContainer: dark ? const Color(0xffdbe7ff) : const Color(0xff26416d),
      surface: palette.sheet,
      surfaceTint: palette.accent,
      onSurface: ink,
      onSurfaceVariant: muted,
      surfaceContainerLowest: palette.canvas,
      surfaceContainerLow: palette.field,
      surfaceContainer: glassPanel,
      surfaceContainerHigh: palette.raised,
      surfaceContainerHighest: palette.control,
      outline: palette.controlOutline,
      outlineVariant: palette.outline,
      primaryContainer: palette.selected,
      onPrimaryContainer: palette.onSelected,
      secondaryContainer: palette.control,
      onSecondaryContainer: ink,
      error: palette.error,
      onError: dark ? const Color(0xff570819) : Colors.white,
      inverseSurface: WorkspacePalette(!dark).panel,
      onInverseSurface: WorkspacePalette(!dark).ink,
      inversePrimary: WorkspacePalette(!dark).accent,
    );
    final disabled = scheme.onSurface.withValues(alpha: .38);
    final disabledBackground = scheme.onSurface.withValues(alpha: .12);
    final glassShape = GlassStyle.shape(dark);
    // M2 RawChip ignores ChipThemeData.color and paints Ink over canvasColor.
    // Supply its legacy fields too, with an opaque tint so the canvas behind
    // a glass card cannot change the selected color.
    final selectedChip = scheme.primaryContainer;
    final chipLabel = TextStyle(
      fontFamily: 'sans-serif',
      fontSize: 14,
      color: WidgetStateColor.resolveWith((states) {
        if (states.contains(WidgetState.disabled)) return disabled;
        return states.contains(WidgetState.selected)
            ? scheme.onPrimaryContainer
            : scheme.onSurface;
      }),
    );
    final foreground = WidgetStateProperty.resolveWith<Color>(
      (states) =>
          states.contains(WidgetState.disabled) ? disabled : scheme.primary,
    );
    final filledForeground = WidgetStateProperty.resolveWith<Color>(
      (states) =>
          states.contains(WidgetState.disabled) ? disabled : scheme.onPrimary,
    );
    final filledBackground = WidgetStateProperty.resolveWith<Color>(
      (states) => states.contains(WidgetState.disabled)
          ? disabledBackground
          : scheme.primary,
    );
    WidgetStateProperty<Color?> overlay(Color color) =>
        WidgetStateProperty.resolveWith((states) {
          if (states.contains(WidgetState.disabled)) return Colors.transparent;
          if (states.contains(WidgetState.pressed) ||
              states.contains(WidgetState.focused)) {
            return color.withValues(alpha: .12);
          }
          if (states.contains(WidgetState.hovered)) {
            return color.withValues(alpha: .08);
          }
          return null;
        });
    final filled = ButtonStyle(
      foregroundColor: filledForeground,
      backgroundColor: filledBackground,
      overlayColor: overlay(scheme.onPrimary),
      minimumSize: const WidgetStatePropertyAll(Size(48, 44)),
      shape: WidgetStatePropertyAll(
        RoundedRectangleBorder(borderRadius: BorderRadius.circular(12)),
      ),
    );
    final plain = ButtonStyle(
      foregroundColor: foreground,
      overlayColor: overlay(scheme.primary),
      minimumSize: const WidgetStatePropertyAll(Size(44, 44)),
      shape: WidgetStatePropertyAll(
        RoundedRectangleBorder(borderRadius: BorderRadius.circular(12)),
      ),
    );
    final selectedFill = WidgetStateProperty.resolveWith<Color>((states) {
      if (states.contains(WidgetState.disabled)) return disabled;
      return states.contains(WidgetState.selected)
          ? scheme.primary
          : Colors.transparent;
    });
    return ThemeData(
      // Keep the established component geometry across Flutter upgrades.
      useMaterial3: false,
      brightness: scheme.brightness,
      // Material 2 widgets also consult these colors outside ColorScheme.
      primaryColor: scheme.primary,
      primaryColorDark: const WorkspacePalette(false).accent,
      primaryColorLight: const WorkspacePalette(true).accent,
      unselectedWidgetColor: scheme.outline,
      focusColor: scheme.primary.withValues(alpha: .12),
      hoverColor: scheme.primary.withValues(alpha: .06),
      highlightColor: scheme.primary.withValues(alpha: .08),
      splashColor: scheme.primary.withValues(alpha: .12),
      colorScheme: scheme,
      scaffoldBackgroundColor: Colors.transparent,
      fontFamily: 'sans-serif',
      disabledColor: disabled,
      canvasColor: scheme.surface,
      hintColor: muted,
      dividerColor: scheme.outlineVariant,
      iconTheme: IconThemeData(color: muted),
      listTileTheme: ListTileThemeData(
        iconColor: muted,
        selectedColor: scheme.primary,
        subtitleTextStyle: TextStyle(
          fontFamily: 'sans-serif', color: muted, fontSize: 14, height: 1.35,
        ),
      ),
      textTheme: (dark ? Typography.whiteMountainView : Typography.blackMountainView)
          .apply(bodyColor: ink, displayColor: ink),
      textSelectionTheme: TextSelectionThemeData(
        cursorColor: scheme.primary,
        selectionHandleColor: scheme.primary,
        selectionColor: scheme.primary.withValues(alpha: dark ? .30 : .19),
      ),
      appBarTheme: AppBarTheme(
        backgroundColor: Colors.transparent,
        foregroundColor: ink,
        systemOverlayStyle: GlassBackground.systemBarsFor(
          dark, transparentStatusBar: true,
        ),
        elevation: 0,
      ),
      tabBarTheme: TabBarThemeData(
        labelColor: scheme.primary,
        unselectedLabelColor: muted,
        indicatorColor: scheme.primary,
        indicatorSize: TabBarIndicatorSize.label,
        labelStyle: const TextStyle(fontSize: 14, fontWeight: FontWeight.w600),
        unselectedLabelStyle: const TextStyle(fontSize: 14, fontWeight: FontWeight.w500),
      ),
      progressIndicatorTheme: ProgressIndicatorThemeData(color: scheme.primary),
      cardTheme: CardThemeData(
        elevation: 0,
        color: glassPanel,
        margin: const EdgeInsets.symmetric(vertical: 6),
        shape: glassShape,
      ),
      dialogTheme: DialogThemeData(
        backgroundColor: glassPanel,
        surfaceTintColor: Colors.transparent,
        shape: glassShape,
        clipBehavior: Clip.antiAlias,
      ),
      bottomSheetTheme: BottomSheetThemeData(
        backgroundColor: glassPanel,
        modalBackgroundColor: glassPanel,
        surfaceTintColor: Colors.transparent,
        shape: GlassStyle.shape(
          dark,
          borderRadius: const BorderRadius.vertical(
            top: Radius.circular(GlassStyle.panelRadius),
          ),
        ),
        clipBehavior: Clip.antiAlias,
      ),
      drawerTheme: DrawerThemeData(
        backgroundColor: glassPanel,
        surfaceTintColor: Colors.transparent,
        shape: GlassStyle.shape(
          dark,
          borderRadius: const BorderRadiusDirectional.horizontal(
            end: Radius.circular(GlassStyle.panelRadius),
          ),
        ),
      ),
      popupMenuTheme: PopupMenuThemeData(
        color: glassPanel,
        surfaceTintColor: Colors.transparent,
        shape: glassShape,
      ),
      inputDecorationTheme: InputDecorationTheme(
        filled: true,
        fillColor: scheme.surfaceContainerLow,
        hintStyle: TextStyle(color: muted),
        labelStyle: TextStyle(color: muted),
        floatingLabelStyle: WidgetStateTextStyle.resolveWith((states) => TextStyle(
          color: states.contains(WidgetState.error)
              ? scheme.error
              : states.contains(WidgetState.focused) ? scheme.primary : muted,
        )),
        contentPadding: const EdgeInsets.symmetric(
          horizontal: 14,
          vertical: 14,
        ),
        border: OutlineInputBorder(borderRadius: BorderRadius.circular(12)),
        enabledBorder: OutlineInputBorder(
          borderRadius: BorderRadius.circular(12),
          borderSide: BorderSide(color: scheme.outlineVariant),
        ),
        focusedBorder: OutlineInputBorder(
          borderRadius: BorderRadius.circular(12),
          borderSide: BorderSide(color: scheme.primary, width: 1.5),
        ),
      ),
      dividerTheme: DividerThemeData(
        color: palette.hairline,
        thickness: .6,
      ),
      tooltipTheme: TooltipThemeData(
        decoration: BoxDecoration(
          color: scheme.inverseSurface,
          borderRadius: BorderRadius.circular(10),
        ),
        textStyle: TextStyle(
          fontFamily: 'sans-serif', color: scheme.onInverseSurface, fontSize: 14,
        ),
      ),
      switchTheme: SwitchThemeData(
        thumbColor: WidgetStateProperty.resolveWith((states) {
          if (states.contains(WidgetState.disabled)) return disabled;
          return states.contains(WidgetState.selected)
              ? scheme.primary
              : scheme.outline;
        }),
        trackColor: WidgetStateProperty.resolveWith((states) {
          if (states.contains(WidgetState.disabled)) {
            return disabledBackground;
          }
          return states.contains(WidgetState.selected)
              ? scheme.primary.withValues(alpha: .38)
              : scheme.onSurface.withValues(alpha: .20);
        }),
        overlayColor: overlay(scheme.primary),
      ),
      checkboxTheme: CheckboxThemeData(
        fillColor: selectedFill,
        checkColor: WidgetStatePropertyAll(scheme.onPrimary),
      ),
      segmentedButtonTheme: SegmentedButtonThemeData(
        style: SegmentedButton.styleFrom(
          backgroundColor: scheme.surface,
          foregroundColor: scheme.onSurfaceVariant,
          selectedBackgroundColor: scheme.primaryContainer,
          selectedForegroundColor: scheme.onPrimaryContainer,
          side: BorderSide(color: scheme.outline.withValues(alpha: .50)),
        ),
      ),
      chipTheme: ChipThemeData(
        selectedColor: selectedChip,
        // ChoiceChip reads the secondary pair, FilterChip reads the first.
        secondarySelectedColor: selectedChip,
        secondaryLabelStyle: chipLabel.copyWith(
          fontWeight: FontWeight.w600,
          color: WidgetStateColor.resolveWith((states) =>
              states.contains(WidgetState.disabled)
                  ? disabled
                  : scheme.onPrimaryContainer),
        ),
        backgroundColor: scheme.surfaceContainerLow,
        disabledColor: Color.alphaBlend(disabledBackground, scheme.surface),
        color: WidgetStateProperty.resolveWith((states) {
          if (states.contains(WidgetState.disabled)) {
            return Color.alphaBlend(disabledBackground, scheme.surface);
          }
          return states.contains(WidgetState.selected)
              ? selectedChip
              : scheme.surfaceContainerLow;
        }),
        checkmarkColor: scheme.primary,
        labelStyle: chipLabel,
        side: BorderSide(color: scheme.outline.withValues(alpha: .5)),
      ),
      radioTheme: RadioThemeData(
        fillColor: WidgetStateProperty.resolveWith((states) {
          if (states.contains(WidgetState.disabled)) return disabled;
          return states.contains(WidgetState.selected)
              ? scheme.primary
              : scheme.outline;
        }),
      ),
      sliderTheme: SliderThemeData(
        activeTrackColor: scheme.primary,
        thumbColor: scheme.primary,
        overlayColor: scheme.primary.withValues(alpha: .12),
        inactiveTrackColor: scheme.primary.withValues(alpha: .20),
        disabledActiveTrackColor: disabled,
        disabledInactiveTrackColor: disabledBackground,
        disabledThumbColor: disabled,
      ),
      textButtonTheme: TextButtonThemeData(style: plain),
      outlinedButtonTheme: OutlinedButtonThemeData(
        style: plain.copyWith(
          side: WidgetStateProperty.resolveWith(
            (states) => BorderSide(
              color: states.contains(WidgetState.disabled)
                  ? disabledBackground
                  : scheme.outline,
            ),
          ),
        ),
      ),
      elevatedButtonTheme: ElevatedButtonThemeData(style: filled),
      filledButtonTheme: FilledButtonThemeData(style: filled),
      floatingActionButtonTheme: FloatingActionButtonThemeData(
        elevation: 2,
        highlightElevation: 4,
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(17)),
        backgroundColor: scheme.primary,
        foregroundColor: scheme.onPrimary,
        focusColor: scheme.onPrimary.withValues(alpha: .12),
        hoverColor: scheme.onPrimary.withValues(alpha: .08),
        splashColor: scheme.onPrimary.withValues(alpha: .12),
      ),
      snackBarTheme: SnackBarThemeData(
        behavior: SnackBarBehavior.floating,
        backgroundColor: scheme.inverseSurface,
        contentTextStyle: TextStyle(
          fontFamily: 'sans-serif', color: scheme.onInverseSurface, fontSize: 14,
        ),
        actionTextColor: scheme.inversePrimary,
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(14)),
      ),
    );
  }
}
