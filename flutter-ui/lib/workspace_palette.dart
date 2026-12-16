import 'package:flutter/material.dart';

/// Shared by the app theme, workspace, glass surfaces and system bars.
class WorkspacePalette {
  const WorkspacePalette(this.dark);
  final bool dark;

  Color get canvas => dark ? const Color(0xff101117) : const Color(0xfff3f4f9);
  Color get panel => dark ? const Color(0xff1b1d28) : const Color(0xfffdfdff);
  Color get sheet => dark ? const Color(0xff191b24) : Colors.white;
  Color get hairline => dark ? const Color(0xff2b2d38) : const Color(0xffe9eaf0);
  Color get outline => dark ? const Color(0xff2d2f3d) : const Color(0xffe5e6ef);
  Color get ink => dark ? const Color(0xfff4f4fc) : const Color(0xff1c1e2a);
  Color get muted => dark ? const Color(0xffbac0d0) : const Color(0xff505365);
  Color get date => dark ? const Color(0xffa3a8bb) : const Color(0xff666a7b);
  Color get accent => dark ? const Color(0xffb4a8ff) : const Color(0xff5949c3);
  Color get active => dark ? const Color(0xff24223b) : const Color(0xfff3f2fd);
  Color get onAccent => dark ? const Color(0xff241b51) : Colors.white;
  Color get field => dark ? const Color(0xff222431) : const Color(0xfff5f5fa);
  Color get raised => dark ? const Color(0xff292b39) : const Color(0xffeeeff6);
  Color get control => dark ? const Color(0xff323443) : const Color(0xffe6e7f0);
  Color get controlOutline => dark ? const Color(0xffa5adbe) : const Color(0xff70748a);
  Color get selected => dark ? const Color(0xff373254) : const Color(0xffe9e6ff);
  Color get onSelected => dark ? const Color(0xffe4deff) : const Color(0xff403290);
  Color get success => dark ? const Color(0xff89ddba) : const Color(0xff146248);
  Color get warning => dark ? const Color(0xffffcb85) : const Color(0xff804506);
  Color get error => dark ? const Color(0xffffaeb3) : const Color(0xffa1273e);

  LinearGradient get actionGradient => LinearGradient(
    begin: Alignment.topLeft,
    end: Alignment.bottomRight,
    colors: [
      dark ? const Color(0xffc7bcff) : const Color(0xff705dd7),
      dark ? const Color(0xffa193f3) : const Color(0xff4836af),
    ],
  );
}
