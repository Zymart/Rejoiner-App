import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import '../services/cloner_bridge.dart';
import '../theme/cyber_theme.dart';

class OwnerTab extends StatefulWidget {
  final void Function(String msg, {bool error}) onSnack;
  final VoidCallback onLicenseRefresh;

  const OwnerTab({
    super.key,
    required this.onSnack,
    required this.onLicenseRefresh,
  });

  @override
  State<OwnerTab> createState() => _OwnerTabState();
}

class _OwnerTabState extends State<OwnerTab> {
  bool _loading = true;
  bool _busy = false;
  Map<String, dynamic> _stats = const {};
  Map<String, dynamic> _config = const {};
  List<Map<String, dynamic>> _keys = const [];
  String _githubLatest = '';

  String _mintTier = 'pro';
  int _mintDays = 30;
  String _lastMintedKey = '';
  String _search = '';

  final TextEditingController _bannerCtrl = TextEditingController();
  final TextEditingController _searchCtrl = TextEditingController();

  @override
  void initState() {
    super.initState();
    _load();
  }

  @override
  void dispose() {
    _bannerCtrl.dispose();
    _searchCtrl.dispose();
    super.dispose();
  }

  Future<void> _load() async {
    setState(() => _loading = true);
    try {
      final res = await ClonerBridge.ownerAppAction('getSummary');
      if (!mounted) return;
      if (res['ok'] == true) {
        final rawStats = (res['stats'] as Map?)?.map((k, v) => MapEntry(k.toString(), v)) ?? const {};
        final rawCfg = (res['config'] as Map?)?.map((k, v) => MapEntry(k.toString(), v)) ?? const {};
        final rawKeys = (res['keys'] as List<dynamic>? ?? const [])
            .whereType<Map>()
            .map((m) => m.map((k, v) => MapEntry(k.toString(), v)))
            .toList();
        setState(() {
          _stats = rawStats;
          _config = rawCfg;
          _keys = rawKeys;
          _githubLatest = res['githubLatestVersion']?.toString() ?? '';
          _bannerCtrl.text = rawCfg['appBroadcastBanner']?.toString() ?? '';
          _loading = false;
        });
      } else {
        setState(() => _loading = false);
        widget.onSnack(res['error']?.toString() ?? 'Could not load owner panel', error: true);
      }
    } catch (e) {
      if (mounted) {
        setState(() => _loading = false);
        widget.onSnack('Owner load error: $e', error: true);
      }
    }
  }

  Future<void> _runOwnerAction(
    String action,
    Map<String, dynamic> params,
    String successMsg, {
    bool refreshLicense = false,
  }) async {
    if (_busy) return;
    setState(() => _busy = true);
    try {
      final res = await ClonerBridge.ownerAppAction(action, params);
      if (!mounted) return;
      if (res['ok'] == true) {
        if (action == 'createKey' && res['key'] != null) {
          final k = res['key'].toString();
          setState(() => _lastMintedKey = k);
          await Clipboard.setData(ClipboardData(text: k));
          widget.onSnack('Generated & copied: $k');
        } else if (action == 'extendAllKeys') {
          widget.onSnack('Extended ${res['updated'] ?? 0} active key(s)!');
        } else {
          widget.onSnack(successMsg);
        }
        await _load();
        if (refreshLicense) widget.onLicenseRefresh();
      } else {
        widget.onSnack(res['error']?.toString() ?? 'Action failed', error: true);
      }
    } catch (e) {
      if (mounted) widget.onSnack('Error: $e', error: true);
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    final maint = _config['maintenanceMode'] == true;
    final storeOpen = _config['storeOpen'] != false;
    final killSwitch = _config['appKillSwitch'] == true;
    final filteredKeys = _keys.where((k) {
      final q = _search.trim().toLowerCase();
      if (q.isEmpty) return true;
      return k['key'].toString().toLowerCase().contains(q) ||
          (k['ownerUsername']?.toString() ?? '').toLowerCase().contains(q) ||
          (k['boundDeviceLabel']?.toString() ?? '').toLowerCase().contains(q);
    }).toList();

    return ListView(
      padding: const EdgeInsets.fromLTRB(16, 16, 16, 40),
      children: [
        Row(
          children: [
            const Icon(Icons.workspace_premium_rounded, color: CyberColors.amber, size: 22),
            const SizedBox(width: 8),
            const Expanded(
              child: Text(
                'OWNER CONTROL',
                style: TextStyle(
                  color: CyberColors.textPrimary,
                  fontSize: 16,
                  fontWeight: FontWeight.w900,
                  letterSpacing: 1.0,
                ),
              ),
            ),
            IconButton(
              onPressed: _loading ? null : _load,
              icon: _loading
                  ? const SizedBox(
                      width: 18,
                      height: 18,
                      child: CircularProgressIndicator(strokeWidth: 2, color: CyberColors.amber),
                    )
                  : const Icon(Icons.refresh_rounded, color: CyberColors.amber),
            ),
          ],
        ),
        const SizedBox(height: 10),
        // Live Stats Grid
        Row(
          children: [
            _statBox('KEYS', '${_stats['totalKeys'] ?? 0}', CyberColors.emerald),
            const SizedBox(width: 8),
            _statBox('UNCLAIMED', '${_stats['unclaimedKeys'] ?? 0}', CyberColors.cyan),
            const SizedBox(width: 8),
            _statBox('BOUND', '${_stats['boundDevices'] ?? 0}', CyberColors.textPrimary),
            const SizedBox(width: 8),
            _statBox('ORDERS', '${_stats['pendingOrders'] ?? 0}', CyberColors.amber),
          ],
        ),
        const SizedBox(height: 14),

        // Quick Generate Redeemable Key
        _card(
          title: 'GENERATE REDEEMABLE KEY',
          icon: Icons.key_rounded,
          accent: CyberColors.emerald,
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Row(
                children: [
                  _pill('PRO (9)', _mintTier == 'pro', () => setState(() => _mintTier = 'pro')),
                  const SizedBox(width: 8),
                  _pill('STARTER (4)', _mintTier == 'starter', () => setState(() => _mintTier = 'starter')),
                ],
              ),
              const SizedBox(height: 8),
              Wrap(
                spacing: 6,
                runSpacing: 6,
                children: [
                  for (final entry in const [
                    ('7d', 7),
                    ('14d', 14),
                    ('30d', 30),
                    ('Lifetime', 0),
                  ])
                    _pill(entry.$1, _mintDays == entry.$2, () => setState(() => _mintDays = entry.$2)),
                ],
              ),
              const SizedBox(height: 10),
              SizedBox(
                width: double.infinity,
                child: ElevatedButton.icon(
                  onPressed: _busy
                      ? null
                      : () => _runOwnerAction(
                            'createKey',
                            {'tier': _mintTier, 'daysValid': _mintDays, 'label': 'Mobile Mint'},
                            'Generated new key!',
                          ),
                  style: ElevatedButton.styleFrom(
                    backgroundColor: CyberColors.emerald,
                    foregroundColor: CyberColors.bg,
                    padding: const EdgeInsets.symmetric(vertical: 12),
                    shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(11)),
                  ),
                  icon: const Icon(Icons.add_circle_rounded, size: 18),
                  label: const Text('GENERATE & COPY KEY', style: TextStyle(fontWeight: FontWeight.w900, fontSize: 12)),
                ),
              ),
              if (_lastMintedKey.isNotEmpty) ...[
                const SizedBox(height: 10),
                InkWell(
                  onTap: () {
                    Clipboard.setData(ClipboardData(text: _lastMintedKey));
                    widget.onSnack('Copied $_lastMintedKey');
                  },
                  child: Container(
                    width: double.infinity,
                    padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 10),
                    decoration: BoxDecoration(
                      color: CyberColors.bg,
                      borderRadius: BorderRadius.circular(10),
                      border: Border.all(color: CyberColors.emerald.withValues(alpha: 0.6)),
                    ),
                    child: Row(
                      children: [
                        Expanded(
                          child: Text(
                            _lastMintedKey,
                            style: const TextStyle(
                              color: CyberColors.emerald,
                              fontFamily: 'monospace',
                              fontWeight: FontWeight.w800,
                              fontSize: 12.5,
                            ),
                          ),
                        ),
                        const Icon(Icons.copy_rounded, size: 16, color: CyberColors.emerald),
                      ],
                    ),
                  ),
                ),
              ],
            ],
          ),
        ),
        const SizedBox(height: 12),

        // Bulk Extend All Active Keys
        _card(
          title: 'BULK EXTEND ALL ACTIVE KEYS',
          icon: Icons.more_time_rounded,
          accent: CyberColors.cyan,
          child: Row(
            children: [
              for (final d in const [1, 3, 7, 30]) ...[
                Expanded(
                  child: OutlinedButton(
                    onPressed: _busy
                        ? null
                        : () => _runOwnerAction('extendAllKeys', {'days': d}, 'Extended all active keys by +${d}d!'),
                    style: OutlinedButton.styleFrom(
                      side: BorderSide(color: CyberColors.cyan.withValues(alpha: 0.6)),
                      foregroundColor: CyberColors.cyan,
                      padding: const EdgeInsets.symmetric(vertical: 10),
                      shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(10)),
                    ),
                    child: Text('+${d}d', style: const TextStyle(fontFamily: 'monospace', fontWeight: FontWeight.w900, fontSize: 12)),
                  ),
                ),
                if (d != 30) const SizedBox(width: 6),
              ],
            ],
          ),
        ),
        const SizedBox(height: 12),

        // Site & App Remote Switches
        _card(
          title: 'SITE & APP REMOTE SWITCHES',
          icon: Icons.admin_panel_settings_rounded,
          accent: CyberColors.amber,
          child: Column(
            children: [
              _switchTile(
                'Maintenance Mode',
                'Locks website & app for non-owners',
                maint,
                (v) => _runOwnerAction(
                  'updateOwnerControl',
                  {'maintenanceMode': v},
                  v ? 'Maintenance Mode ON' : 'Maintenance Mode OFF',
                  refreshLicense: true,
                ),
                danger: true,
              ),
              _switchTile(
                'Store Open for Orders',
                'Allow or pause customer checkout',
                storeOpen,
                (v) => _runOwnerAction(
                  'updateOwnerControl',
                  {'storeOpen': v},
                  v ? 'Store Opened' : 'Store Paused',
                ),
              ),
              _switchTile(
                'Emergency App Kill Switch',
                'Pause all non-owner ReLife apps',
                killSwitch,
                (v) => _runOwnerAction(
                  'updateOwnerControl',
                  {'appKillSwitch': v},
                  v ? 'App Kill Switch ENABLED' : 'App Kill Switch DISABLED',
                  refreshLicense: true,
                ),
                danger: true,
              ),
              const SizedBox(height: 8),
              Row(
                children: [
                  Expanded(
                    child: TextField(
                      controller: _bannerCtrl,
                      style: const TextStyle(color: CyberColors.textPrimary, fontSize: 12),
                      decoration: InputDecoration(
                        hintText: 'Live App Broadcast Banner...',
                        hintStyle: TextStyle(color: CyberColors.textSecondary.withValues(alpha: 0.55), fontSize: 11.5),
                        filled: true,
                        fillColor: CyberColors.bg,
                        contentPadding: const EdgeInsets.symmetric(horizontal: 12, vertical: 10),
                        border: OutlineInputBorder(borderRadius: BorderRadius.circular(10)),
                      ),
                    ),
                  ),
                  const SizedBox(width: 8),
                  ElevatedButton(
                    onPressed: _busy
                        ? null
                        : () => _runOwnerAction(
                              'updateOwnerControl',
                              {'appBroadcastBanner': _bannerCtrl.text.trim()},
                              'Broadcast banner saved!',
                              refreshLicense: true,
                            ),
                    style: ElevatedButton.styleFrom(
                      backgroundColor: CyberColors.cyan,
                      foregroundColor: CyberColors.bg,
                      padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 11),
                      shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(10)),
                    ),
                    child: const Text('SAVE', style: TextStyle(fontWeight: FontWeight.w900, fontSize: 11.5)),
                  ),
                ],
              ),
              const SizedBox(height: 10),
              SizedBox(
                width: double.infinity,
                child: ElevatedButton.icon(
                  onPressed: _busy
                      ? null
                      : () => _runOwnerAction(
                            'pushUpdateAll',
                            {'forceUpdate': true},
                            'Pushed Update All OTA signal!',
                          ),
                  style: ElevatedButton.styleFrom(
                    backgroundColor: CyberColors.amber,
                    foregroundColor: CyberColors.bg,
                    padding: const EdgeInsets.symmetric(vertical: 12),
                    shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(11)),
                  ),
                  icon: const Icon(Icons.rocket_launch_rounded, size: 17),
                  label: Text(
                    _githubLatest.isNotEmpty
                        ? 'PUSH UPDATE ALL (v$_githubLatest)'
                        : 'PUSH UPDATE ALL (OTA)',
                    style: const TextStyle(fontWeight: FontWeight.w900, fontSize: 12),
                  ),
                ),
              ),
            ],
          ),
        ),
        const SizedBox(height: 12),

        // Quick Key Time / HWID / Ban Manager
        _card(
          title: 'KEYS MANAGER (${filteredKeys.length})',
          icon: Icons.manage_accounts_rounded,
          accent: CyberColors.emerald,
          child: Column(
            children: [
              TextField(
                controller: _searchCtrl,
                onChanged: (v) => setState(() => _search = v),
                style: const TextStyle(color: CyberColors.textPrimary, fontSize: 12),
                decoration: InputDecoration(
                  prefixIcon: const Icon(Icons.search_rounded, size: 18, color: CyberColors.textSecondary),
                  hintText: 'Search key, user, device...',
                  hintStyle: TextStyle(color: CyberColors.textSecondary.withValues(alpha: 0.6), fontSize: 11.5),
                  filled: true,
                  fillColor: CyberColors.bg,
                  contentPadding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
                  border: OutlineInputBorder(borderRadius: BorderRadius.circular(10)),
                ),
              ),
              const SizedBox(height: 10),
              if (filteredKeys.isEmpty)
                const Padding(
                  padding: EdgeInsets.all(14),
                  child: Text('No keys found.', style: TextStyle(color: CyberColors.textSecondary, fontSize: 12)),
                )
              else
                for (final k in filteredKeys.take(25)) ...[
                  _keyRow(k),
                  const SizedBox(height: 8),
                ],
            ],
          ),
        ),
      ],
    );
  }

  Widget _keyRow(Map<String, dynamic> k) {
    final code = k['key']?.toString() ?? '';
    final banned = k['status']?.toString() == 'banned';
    final bound = k['hwidBound'] == true;
    final days = (k['durationDays'] as num?)?.toInt() ?? 0;
    final owner = k['isRedeemed'] == true
        ? (k['ownerGlobalName']?.toString().isNotEmpty == true
            ? k['ownerGlobalName'].toString()
            : (k['ownerUsername']?.toString() ?? 'Redeemed'))
        : 'UNCLAIMED';

    return Container(
      padding: const EdgeInsets.all(10),
      decoration: BoxDecoration(
        color: CyberColors.bg,
        borderRadius: BorderRadius.circular(11),
        border: Border.all(color: banned ? CyberColors.crimson.withValues(alpha: 0.6) : CyberColors.border),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Expanded(
                child: Text(
                  code,
                  style: const TextStyle(
                    color: CyberColors.textPrimary,
                    fontFamily: 'monospace',
                    fontSize: 11.5,
                    fontWeight: FontWeight.w800,
                  ),
                ),
              ),
              InkWell(
                onTap: () {
                  Clipboard.setData(ClipboardData(text: code));
                  widget.onSnack('Copied $code');
                },
                child: const Icon(Icons.copy_rounded, size: 15, color: CyberColors.cyan),
              ),
            ],
          ),
          const SizedBox(height: 3),
          Text(
            '$owner • ${(k['tier'] ?? 'pro').toString().toUpperCase()} • ${days > 0 ? "${days}d" : "Lifetime"}${bound ? " • ${k['boundDeviceLabel']}" : ""}',
            style: const TextStyle(color: CyberColors.textSecondary, fontSize: 10.5),
          ),
          const SizedBox(height: 7),
          Wrap(
            spacing: 6,
            runSpacing: 6,
            children: [
              _miniBtn('+7d', CyberColors.emerald, () => _runOwnerAction('extendKeyTime', {'targetKey': code, 'mode': 'extend', 'days': 7}, 'Extended $code by +7d')),
              _miniBtn('+30d', CyberColors.emerald, () => _runOwnerAction('extendKeyTime', {'targetKey': code, 'mode': 'extend', 'days': 30}, 'Extended $code by +30d')),
              _miniBtn('Lifetime', CyberColors.cyan, () => _runOwnerAction('extendKeyTime', {'targetKey': code, 'mode': 'lifetime'}, 'Set $code to Lifetime')),
              if (bound)
                _miniBtn('Reset HWID', CyberColors.amber, () => _runOwnerAction('resetHwid', {'targetKey': code}, 'Cleared HWID on $code')),
              _miniBtn(
                banned ? 'Unban' : 'Ban',
                banned ? CyberColors.emerald : CyberColors.crimson,
                () => _runOwnerAction('toggleBanKey', {'targetKey': code}, banned ? 'Unbanned $code' : 'Banned $code'),
              ),
            ],
          ),
        ],
      ),
    );
  }

  Widget _miniBtn(String text, Color c, VoidCallback onTap) {
    return InkWell(
      borderRadius: BorderRadius.circular(7),
      onTap: _busy ? null : onTap,
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 4),
        decoration: BoxDecoration(
          color: c.withValues(alpha: 0.14),
          borderRadius: BorderRadius.circular(7),
          border: Border.all(color: c.withValues(alpha: 0.55)),
        ),
        child: Text(text, style: TextStyle(color: c, fontSize: 10.5, fontWeight: FontWeight.w800)),
      ),
    );
  }

  Widget _switchTile(String title, String sub, bool val, ValueChanged<bool> onChanged, {bool danger = false}) {
    return Padding(
      padding: const EdgeInsets.only(bottom: 6),
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 6),
        decoration: BoxDecoration(
          color: CyberColors.bg,
          borderRadius: BorderRadius.circular(10),
          border: Border.all(color: CyberColors.border),
        ),
        child: Row(
          children: [
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(title, style: const TextStyle(color: CyberColors.textPrimary, fontSize: 12, fontWeight: FontWeight.w800)),
                  Text(sub, style: const TextStyle(color: CyberColors.textSecondary, fontSize: 10.5)),
                ],
              ),
            ),
            Switch(
              value: val,
              activeThumbColor: danger ? CyberColors.crimson : CyberColors.emerald,
              onChanged: _busy ? null : onChanged,
            ),
          ],
        ),
      ),
    );
  }

  Widget _statBox(String label, String value, Color color) {
    return Expanded(
      child: Container(
        padding: const EdgeInsets.symmetric(vertical: 10, horizontal: 6),
        decoration: BoxDecoration(
          color: CyberColors.surface,
          borderRadius: BorderRadius.circular(12),
          border: Border.all(color: CyberColors.border),
        ),
        child: Column(
          children: [
            Text(value, style: TextStyle(color: color, fontFamily: 'monospace', fontSize: 17, fontWeight: FontWeight.w900)),
            const SizedBox(height: 2),
            Text(label, style: const TextStyle(color: CyberColors.textSecondary, fontSize: 9.5, fontWeight: FontWeight.w700)),
          ],
        ),
      ),
    );
  }

  Widget _pill(String label, bool active, VoidCallback onTap) {
    return InkWell(
      borderRadius: BorderRadius.circular(8),
      onTap: onTap,
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 11, vertical: 6),
        decoration: BoxDecoration(
          color: active ? CyberColors.emerald.withValues(alpha: 0.2) : CyberColors.bg,
          borderRadius: BorderRadius.circular(8),
          border: Border.all(color: active ? CyberColors.emerald : CyberColors.border),
        ),
        child: Text(
          label,
          style: TextStyle(
            color: active ? CyberColors.emerald : CyberColors.textSecondary,
            fontSize: 11,
            fontWeight: FontWeight.w800,
          ),
        ),
      ),
    );
  }

  Widget _card({
    required String title,
    required IconData icon,
    required Color accent,
    required Widget child,
  }) {
    return Container(
      padding: const EdgeInsets.all(14),
      decoration: BoxDecoration(
        color: CyberColors.surface.withValues(alpha: 0.96),
        borderRadius: BorderRadius.circular(16),
        border: Border.all(color: accent.withValues(alpha: 0.35)),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Icon(icon, color: accent, size: 17),
              const SizedBox(width: 7),
              Text(
                title,
                style: TextStyle(color: accent, fontSize: 11.5, fontWeight: FontWeight.w900, letterSpacing: 0.7),
              ),
            ],
          ),
          const SizedBox(height: 10),
          child,
        ],
      ),
    );
  }
}
