import 'package:flutter/material.dart';
import 'workspace_models.dart';
import 'platinum_file_icon.dart';

export 'workspace_palette.dart';

/// Shared file and project presentation; behavior stays in the browser policy.
class WorkspaceFileIcon extends StatelessWidget {
  final Map<String, dynamic> file;
  final double size;
  const WorkspaceFileIcon({super.key, required this.file, this.size = 42});

  @override
  Widget build(BuildContext context) {
    final ext = fileExtension(file);
    final kind = file['pendingSample'] == true
        ? 'pending'
        : file['directory'] == true
            ? (file['project'] == true ? 'project' : 'folder')
            : ext.isEmpty ? 'file' : ext;
    return ExcludeSemantics(
      child: PlatinumFileIcon(
        kind: kind,
        name: file['name']?.toString() ?? '',
        size: size,
      ),
    );
  }
}

class WorkspaceTag extends StatelessWidget {
  final String label;
  const WorkspaceTag(this.label, {super.key});
  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    return Container(
        constraints: const BoxConstraints(maxWidth: 200),
        padding: const EdgeInsets.symmetric(horizontal: 7, vertical: 3),
        decoration: BoxDecoration(
            color: scheme.primary.withValues(alpha: .08),
            borderRadius: BorderRadius.circular(6)),
        child: Text(label, maxLines: 1, overflow: TextOverflow.ellipsis,
            style: TextStyle(fontSize: 10, fontWeight: FontWeight.w600, color: scheme.primary)));
  }
}
