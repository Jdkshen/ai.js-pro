part of 'main.dart';

class _WorkspaceCreateButton extends StatelessWidget {
  const _WorkspaceCreateButton({
    required this.palette,
    required this.expanded,
    required this.onPressed,
  });

  final WorkspacePalette palette;
  final bool expanded;
  final VoidCallback? onPressed;

  @override
  Widget build(BuildContext context) {
    final busy = onPressed == null;
    final foreground = busy ? palette.muted : palette.onAccent;
    return Tooltip(
      message: expanded ? '收起新建菜单' : '新建菜单',
      child: Material(
        color: busy ? palette.panel : palette.accent,
        shadowColor: palette.accent.withValues(alpha: .28),
        elevation: 2,
        borderRadius: BorderRadius.circular(17),
        clipBehavior: Clip.antiAlias,
        child: Ink(
          decoration: BoxDecoration(
            gradient: busy ? null : palette.actionGradient,
          ),
          child: InkWell(
            onTap: onPressed,
            child: ConstrainedBox(
              constraints: const BoxConstraints(minWidth: 101, minHeight: 48),
              child: Padding(
                padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 8),
                child: Row(
                  mainAxisSize: MainAxisSize.min,
                  mainAxisAlignment: MainAxisAlignment.center,
                  children: [
                    Icon(busy ? Icons.hourglass_top_rounded
                        : expanded ? Icons.close_rounded : Icons.add_rounded,
                        color: foreground, size: 22),
                    const SizedBox(width: 8),
                    Text(busy ? '处理中' : expanded ? '收起' : '新建',
                        style: TextStyle(fontWeight: FontWeight.w600,
                            fontSize: 15, color: foreground)),
                  ],
                ),
              ),
            ),
          ),
        ),
      ),
    );
  }
}

class _WorkspaceCreateMenu extends StatelessWidget {
  const _WorkspaceCreateMenu({required this.onSelected});

  final ValueChanged<String>? onSelected;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final palette = WorkspacePalette(theme.brightness == Brightness.dark);
    final width = (MediaQuery.sizeOf(context).width - 32).clamp(0, 184);
    return SizedBox(
      width: width.toDouble(),
      child: Material(
        color: palette.panel,
        shape: GlassStyle.shape(theme.brightness == Brightness.dark),
        elevation: 4,
        clipBehavior: Clip.antiAlias,
        child: SingleChildScrollView(
          padding: const EdgeInsets.all(4),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              for (final (kind, title, icon) in const [
                ('file', '文件', Icons.description_outlined),
                ('project', '项目', Icons.folder_special_outlined),
                ('folder', '文件夹', Icons.folder_outlined),
                ('import', '导入', Icons.file_download_outlined),
              ])
                InkWell(
                  borderRadius: BorderRadius.circular(12),
                  onTap: onSelected == null ? null : () => onSelected!(kind),
                  child: ConstrainedBox(
                    constraints: const BoxConstraints(minHeight: 48),
                    child: Padding(
                      padding: const EdgeInsets.symmetric(horizontal: 12),
                      child: Row(
                        children: [
                          Icon(
                            icon,
                            size: 21,
                            color: palette.accent,
                          ),
                          const SizedBox(width: 12),
                          Expanded(child: Text(title)),
                        ],
                      ),
                    ),
                  ),
                ),
            ],
          ),
        ),
      ),
    );
  }
}

class _WorkspaceCreation {
  const _WorkspaceCreation(this.name, this.engine);

  final String name, engine;
}

class _WorkspaceCreateDialog extends StatefulWidget {
  const _WorkspaceCreateDialog({
    required this.project,
    required this.directory,
    required this.existing,
    required this.initialEngine,
    required this.engineLocked,
  });

  final bool project, engineLocked;
  final String directory, initialEngine;
  final List<String> existing;

  @override
  State<_WorkspaceCreateDialog> createState() => _WorkspaceCreateDialogState();
}

class _WorkspaceCreateDialogState extends State<_WorkspaceCreateDialog> {
  late final input = TextEditingController(
    text: widget.project ? '新项目' : '新脚本',
  );
  final inputFocus = FocusNode();
  late String engine = widget.initialEngine;
  String? error;
  bool submitted = false;

  bool get node => engine == 'node';

  String get resolvedName {
    final name = input.text.trim();
    if (widget.project || name.isEmpty || name.contains('.')) return name;
    return '$name${node ? '.node.js' : '.js'}';
  }

  String get destination {
    final name = resolvedName;
    if (name.isEmpty) return widget.directory;
    final slash = widget.directory.endsWith('/') ? '' : '/';
    final path = '${widget.directory}$slash$name';
    return widget.project ? '$path/${node ? 'main.node.js' : 'main.js'}' : path;
  }

  @override
  void dispose() {
    input.dispose();
    inputFocus.dispose();
    super.dispose();
  }

  void selectEngine(Set<String> selection) {
    final selected = selection.single;
    if (selected == engine) return;
    setState(() {
      engine = selected;
      error = null;
      if (widget.project) return;
      final current = input.text;
      final lower = current.toLowerCase();
      String next = current;
      if (node && lower.endsWith('.js') && !lower.endsWith('.node.js')) {
        next = '${current.substring(0, current.length - 3)}.node.js';
      } else if (!node && lower.endsWith('.node.js')) {
        next = '${current.substring(0, current.length - 8)}.js';
      }
      if (next != current) {
        input.value = TextEditingValue(
          text: next,
          selection: TextSelection.collapsed(offset: next.length),
        );
      }
    });
  }

  void submit() {
    if (submitted) return;
    final name = resolvedName;
    final problem = name.length > 128
        ? '名称过长（最多 128 个字符）'
        : workspaceNameError(name, widget.existing, script: !widget.project);
    if (problem != null) {
      setState(() => error = problem);
      inputFocus.requestFocus();
      return;
    }
    submitted = true;
    Navigator.pop(context, _WorkspaceCreation(name, engine));
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    final project = widget.project;
    final icon = project
        ? Icons.folder_special_outlined
        : Icons.description_outlined;
    return AlertDialog(
      scrollable: true,
      insetPadding: const EdgeInsets.symmetric(horizontal: 20, vertical: 16),
      constraints: const BoxConstraints(maxWidth: 460),
      titlePadding: const EdgeInsets.fromLTRB(20, 20, 20, 0),
      title: Row(
        children: [
          Container(
            width: 40,
            height: 40,
            decoration: BoxDecoration(
              color: colors.primaryContainer,
              borderRadius: BorderRadius.circular(12),
            ),
            child: Icon(icon, size: 22, color: colors.onPrimaryContainer),
          ),
          const SizedBox(width: 12),
          Expanded(child: Text(project ? '新建项目' : '新建文件')),
        ],
      ),
      contentPadding: const EdgeInsets.fromLTRB(20, 18, 20, 4),
      content: SizedBox(
        width: 420,
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            TextField(
              controller: input,
              focusNode: inputFocus,
              autocorrect: false,
              textInputAction: TextInputAction.done,
              decoration: InputDecoration(
                labelText: project ? '项目名' : '文件名',
                errorText: error,
                errorMaxLines: 2,
                suffixIcon: input.text.isEmpty
                    ? null
                    : IconButton(
                        tooltip: '清空名称',
                        icon: const Icon(Icons.close_rounded),
                        onPressed: () {
                          input.clear();
                          inputFocus.requestFocus();
                          setState(() => error = null);
                        },
                      ),
              ),
              onChanged: (_) => setState(() => error = null),
              onSubmitted: (_) => submit(),
            ),
            const SizedBox(height: 16),
            Text('脚本引擎', style: theme.textTheme.labelLarge),
            const SizedBox(height: 8),
            if (widget.engineLocked)
              Wrap(
                spacing: 8,
                runSpacing: 4,
                crossAxisAlignment: WrapCrossAlignment.center,
                children: [
                  Icon(
                    Icons.lock_outline_rounded,
                    size: 17,
                    color: colors.onSurfaceVariant,
                  ),
                  const Text('Node.js'),
                  Text(
                    '跟随项目',
                    style: theme.textTheme.bodySmall?.copyWith(
                      color: colors.onSurfaceVariant,
                    ),
                  ),
                ],
              )
            else
              SegmentedButton<String>(
                expandedInsets: EdgeInsets.zero,
                segments: const [
                  ButtonSegment(value: 'rhino', label: Text('Rhino')),
                  ButtonSegment(value: 'node', label: Text('Node.js')),
                ],
                selected: {engine},
                onSelectionChanged: selectEngine,
              ),
            const SizedBox(height: 16),
            DecoratedBox(
              decoration: BoxDecoration(
                color: colors.surfaceContainerHighest.withValues(alpha: .55),
                border: Border.all(color: colors.outlineVariant),
                borderRadius: BorderRadius.circular(12),
              ),
              child: Padding(
                padding: const EdgeInsets.all(12),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      project ? '项目入口' : '创建位置',
                      style: theme.textTheme.labelMedium?.copyWith(
                        color: colors.onSurfaceVariant,
                      ),
                    ),
                    const SizedBox(height: 4),
                    Text(
                      destination,
                      maxLines: 3,
                      overflow: TextOverflow.ellipsis,
                      style: theme.textTheme.bodySmall,
                    ),
                    if (project && resolvedName.isNotEmpty) ...[
                      const SizedBox(height: 4),
                      Text(
                        '同时生成 project.json',
                        style: theme.textTheme.bodySmall?.copyWith(
                          color: colors.onSurfaceVariant,
                        ),
                      ),
                    ],
                  ],
                ),
              ),
            ),
          ],
        ),
      ),
      actionsPadding: const EdgeInsets.fromLTRB(20, 10, 20, 16),
      actions: [
        TextButton(
          onPressed: () => Navigator.pop(context),
          child: const Text('取消'),
        ),
        FilledButton(onPressed: submit, child: Text(project ? '创建项目' : '创建文件')),
      ],
    );
  }
}
