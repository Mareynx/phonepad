/* ==========================================================================
   PhonePad // PP-DS4 Hardware Telemetry Console — Client Runtime
   Decoupled 30Hz WS ingest + 60fps rAF cached DOM/SVG renderer
   ========================================================================== */

(() => {
  'use strict';

  const MAX_SLOTS = 4;
  const SPARKLINE_LIMIT = 60;
  const STICK_MAX_TRAVEL = 31; // px within 50px recessed bowl (19px puck radius)
  const TP_X = 305;
  const TP_Y = 88;
  const TP_W = 250;
  const TP_H = 122;
  const TP_MAX_X = 1919;
  const TP_MAX_Y = 942;

  const DEFAULT_LIGHTBARS = [
    [59, 130, 246],  // P1 #3B82F6
    [239, 68, 68],   // P2 #EF4444
    [16, 185, 129],  // P3 #10B981
    [236, 72, 153],  // P4 #EC4899
  ];

  // DS4 wButtons bitmasks (PROTOCOL_CONTRACT.md)
  const BTN_SQUARE   = 1 << 4;
  const BTN_CROSS    = 1 << 5;
  const BTN_CIRCLE   = 1 << 6;
  const BTN_TRIANGLE = 1 << 7;
  const BTN_L1       = 1 << 8;
  const BTN_R1       = 1 << 9;
  const BTN_L2_DIG   = 1 << 10;
  const BTN_R2_DIG   = 1 << 11;
  const BTN_SHARE    = 1 << 12;
  const BTN_OPTIONS  = 1 << 13;
  const BTN_L3       = 1 << 14;
  const BTN_R3       = 1 << 15;

  // DS4 special bitmasks
  const SPEC_PS       = 1 << 0;
  const SPEC_TP_CLICK = 1 << 1;

  // Layout Designer Schema Constants (PROTOCOL_CONTRACT.md Section 5)
  const VALID_TYPES = ['button', 'stick', 'dpad', 'trigger', 'touchpad'];
  const VALID_BINDINGS = [
    'dpad', 'left_stick', 'right_stick', 'touchpad',
    'cross', 'circle', 'square', 'triangle',
    'l1', 'r1', 'l2', 'r2', 'l3', 'r3',
    'share', 'options', 'ps', 'touchpad_click',
  ];
  const VALID_GLYPHS = ['none', 'cross', 'circle', 'square', 'triangle', 'home'];
  const VALID_SHAPES = ['circle', 'rect', 'pill', 'cross'];
  const VALID_ACCENTS = ['default', 'vermilion', 'mint', 'emerald', 'coral', 'cobalt', 'orchid'];

  const ACCENT_HEX = {
    default: '#5B6270',
    vermilion: '#FF5722',
    mint: '#2DD4BF',
    emerald: '#34D399',
    coral: '#FB7185',
    cobalt: '#60A5FA',
    orchid: '#E879F9',
  };

  const TYPE_SHORT = {
    button: 'BTN',
    stick: 'STK',
    dpad: 'DPD',
    trigger: 'TRG',
    touchpad: 'TP',
  };

  const GLYPH_DEFAULT_COLOR = {
    triangle: '#34D399',
    circle: '#FB7185',
    cross: '#60A5FA',
    square: '#E879F9',
    home: '#EAECEF',
  };

  const QUICK_STAMP_TEMPLATES = {
    triangle:       { type: 'button', binding: 'triangle', label: 'TRI', glyph: 'triangle', shape: 'circle', size: 0.14, height: 0.14, accent: 'emerald' },
    circle:         { type: 'button', binding: 'circle', label: 'CIR', glyph: 'circle', shape: 'circle', size: 0.14, height: 0.14, accent: 'coral' },
    cross:          { type: 'button', binding: 'cross', label: 'CRS', glyph: 'cross', shape: 'circle', size: 0.14, height: 0.14, accent: 'cobalt' },
    square:         { type: 'button', binding: 'square', label: 'SQR', glyph: 'square', shape: 'circle', size: 0.14, height: 0.14, accent: 'orchid' },
    l1:             { type: 'button', binding: 'l1', label: 'L1', glyph: 'none', shape: 'pill', size: 0.12, height: 0.09, accent: 'default' },
    r1:             { type: 'button', binding: 'r1', label: 'R1', glyph: 'none', shape: 'pill', size: 0.12, height: 0.09, accent: 'default' },
    l2:             { type: 'trigger', binding: 'l2', label: 'L2', glyph: 'none', shape: 'rect', size: 0.11, height: 0.14, accent: 'vermilion' },
    r2:             { type: 'trigger', binding: 'r2', label: 'R2', glyph: 'none', shape: 'rect', size: 0.11, height: 0.14, accent: 'vermilion' },
    l3:             { type: 'button', binding: 'l3', label: 'L3', glyph: 'none', shape: 'circle', size: 0.11, height: 0.11, accent: 'default' },
    r3:             { type: 'button', binding: 'r3', label: 'R3', glyph: 'none', shape: 'circle', size: 0.11, height: 0.11, accent: 'default' },
    share:          { type: 'button', binding: 'share', label: 'SHARE', glyph: 'none', shape: 'pill', size: 0.09, height: 0.07, accent: 'default' },
    options:        { type: 'button', binding: 'options', label: 'OPT', glyph: 'none', shape: 'pill', size: 0.09, height: 0.07, accent: 'default' },
    ps:             { type: 'button', binding: 'ps', label: 'PS', glyph: 'home', shape: 'circle', size: 0.11, height: 0.11, accent: 'vermilion' },
    touchpad_click: { type: 'button', binding: 'touchpad_click', label: 'TP-CLK', glyph: 'none', shape: 'pill', size: 0.12, height: 0.08, accent: 'mint' },
  };

  // ========================================================================
  // APPLICATION STATE
  // ========================================================================

  const appState = {
    mode: 'bench', // 'bench' | 'designer'
    hostName: '--',
    udpPort: 42420,
    discoveryPort: 42421,
    httpPort: 8080,
    vigemReady: null,
    vigemMode: 'mock',
    vigemError: null,
    apkAvailable: false,
    apkSizeBytes: 0,
    ips: [],
    selectedIp: '',
    selectedSlot: 0,
    userSelectedSlot: false,
    wsState: 'init', // 'init' | 'live' | 'reconnecting' | 'offline'
    slots: Array.from({ length: MAX_SLOTS }, (_, i) => makeEmptySlot(i)),
    rttHistory: Array.from({ length: MAX_SLOTS }, () => []),
    dirtySlots: true,
    dirtyBench: true,
    dirtySparkline: true,
    // Layout State
    activeLayoutId: 'ds4_default',
    activeLayoutName: 'DualShock 4 Classic',
    layoutRev: 0,
    slotLayoutOverrides: {},
    layouts: [],
    lastSlotLayoutSig: '',
  };

  const designerState = {
    loadedId: null,
    draft: null,
    selectedCtrlIndex: -1,
    viewMode: 'visual', // 'visual' | 'yaml'
    snapGrid: true,
    dirty: false,
    yamlDirty: false,
    isNewUnsaved: false,
    saving: false,
    dragState: null,
    toastTimer: null,
    externalSyncTimer: null,
  };

  function makeEmptySlot(index) {
    return {
      slot: index,
      connected: false,
      idle: false,
      client_id: 0,
      device_name: '',
      ip: '',
      battery_pct: 255,
      rtt_ms: 0,
      hz: 0,
      jitter_ms: 0,
      packet_loss_pct: 0,
      lightbar: DEFAULT_LIGHTBARS[index % DEFAULT_LIGHTBARS.length].slice(),
      rumble: [0, 0],
      state: {
        lx: 128,
        ly: 128,
        rx: 128,
        ry: 128,
        l2: 0,
        r2: 0,
        dpad: 8,
        buttons: 8,
        special: 0,
        gyro: [0, 0, 0],
        accel: [0, 0, 8192],
        touch: [
          { active: false, id: 0, x: 0, y: 0 },
          { active: false, id: 0, x: 0, y: 0 },
        ],
      },
    };
  }

  // ========================================================================
  // CACHED DOM & SVG REFERENCES
  // ========================================================================

  const els = {};
  const slotRefs = [];

  function cacheElements() {
    const byId = (id) => document.getElementById(id);

    els.hostName = byId('host-name');
    els.discoveryPortLabel = byId('discovery-port-label');
    els.udpPortLabel = byId('udp-port-label');
    els.vigemPill = byId('vigem-pill');
    els.vigemLed = byId('vigem-led');
    els.vigemText = byId('vigem-text');
    els.mockBanner = byId('mock-banner');
    els.vigemErrorDetail = byId('vigem-error-detail');
    els.copySetupBtn = byId('copy-setup-btn');

    els.ipSelect = byId('ip-select');
    els.wsPill = byId('ws-pill');
    els.wsLed = byId('ws-led');
    els.wsText = byId('ws-text');

    // Mode Switcher & Active Layout Header
    els.modeBenchBtn = byId('mode-bench-btn');
    els.modeDesignerBtn = byId('mode-designer-btn');
    els.activeLayoutPill = byId('active-layout-pill');
    els.activeLayoutName = byId('active-layout-name');
    els.activeLayoutRev = byId('active-layout-rev');
    els.benchView = byId('bench-view');
    els.designerView = byId('designer-view');

    // Designer Toolbar & Error Banner
    els.designerLayoutSelect = byId('designer-layout-select');
    els.designerBuiltinBadge = byId('designer-builtin-badge');
    els.designerNewBtn = byId('designer-new-btn');
    els.designerDupBtn = byId('designer-dup-btn');
    els.designerDeleteBtn = byId('designer-delete-btn');
    els.designerImportFile = byId('designer-import-file');
    els.designerImportBtn = byId('designer-import-btn');
    els.designerExportBtn = byId('designer-export-btn');
    els.designerSaveBtn = byId('designer-save-btn');
    els.designerNameInput = byId('designer-name-input');
    els.designerIdInput = byId('designer-id-input');
    els.orientLandscapeBtn = byId('orient-landscape-btn');
    els.orientPortraitBtn = byId('orient-portrait-btn');
    els.imuDs4Btn = byId('imu-ds4-btn');
    els.imuWiiBtn = byId('imu-wii-btn');
    els.designerGridBtn = byId('designer-grid-btn');
    els.viewVisualBtn = byId('view-visual-btn');
    els.viewYamlBtn = byId('view-yaml-btn');
    els.designerErrorBanner = byId('designer-error-banner');
    els.designerErrorText = byId('designer-error-text');
    els.designerErrorClose = byId('designer-error-close');

    // Designer Visual Workspace & Canvas
    els.designerVisualWorkspace = byId('designer-visual-workspace');
    els.designerYamlWorkspace = byId('designer-yaml-workspace');
    els.designerLayersCount = byId('designer-layers-count');
    els.designerLayersList = byId('designer-layers-list');
    els.stageOrientLabel = byId('stage-orient-label');
    els.stageCoordReadout = byId('stage-coord-readout');
    els.stageCountReadout = byId('stage-count-readout');
    els.stageGridCorner = byId('stage-grid-corner');
    els.stageImuReadout = byId('stage-imu-readout');
    els.phoneFrame = byId('phone-frame');
    els.phoneSafeArea = byId('phone-safe-area');
    els.phoneEmptyHint = byId('phone-empty-hint');
    els.phoneControlsLayer = byId('phone-controls-layer');

    // Designer Inspector
    els.inspCtrlIdBadge = byId('insp-ctrl-id-badge');
    els.inspectorEmpty = byId('inspector-empty');
    els.inspectorForm = byId('inspector-form');
    els.inspId = byId('insp-id');
    els.inspBinding = byId('insp-binding');
    els.inspType = byId('insp-type');
    els.inspLabel = byId('insp-label');
    els.inspGlyph = byId('insp-glyph');
    els.inspShape = byId('insp-shape');
    els.inspAccentSwatches = byId('insp-accent-swatches');
    els.inspX = byId('insp-x');
    els.inspXVal = byId('insp-x-val');
    els.inspY = byId('insp-y');
    els.inspYVal = byId('insp-y-val');
    els.inspSize = byId('insp-size');
    els.inspSizeVal = byId('insp-size-val');
    els.inspSizeLabel = byId('insp-size-label');
    els.inspHeightGroup = byId('insp-height-group');
    els.inspHeight = byId('insp-height');
    els.inspHeightVal = byId('insp-height-val');
    els.inspTriggerGroup = byId('insp-trigger-group');
    els.inspAxisNormal = byId('insp-axis-normal');
    els.inspAxisInvert = byId('insp-axis-invert');
    els.inspFillDown = byId('insp-fill-down');
    els.inspFillUp = byId('insp-fill-up');
    els.inspDupBtn = byId('insp-dup-btn');
    els.inspRemoveBtn = byId('insp-remove-btn');

    // YAML Code Editor
    els.yamlStatsReadout = byId('yaml-stats-readout');
    els.yamlApplyBtn = byId('yaml-apply-btn');
    els.yamlCopyBtn = byId('yaml-copy-btn');
    els.designerYamlEditor = byId('designer-yaml-editor');

    // Toast
    els.toastBanner = byId('toast-banner');
    els.toastLed = byId('toast-led');
    els.toastText = byId('toast-text');

    els.onlineCounter = byId('online-counter');
    els.slotRack = byId('slot-rack');

    // Pairing & APK Bay
    els.tabPair = byId('tab-pair');
    els.tabApk = byId('tab-apk');
    els.apkTabDot = byId('apk-tab-dot');
    els.panelPair = byId('panel-pair');
    els.panelApk = byId('panel-apk');
    els.qrPairImg = byId('qr-pair-img');
    els.pairAddrText = byId('pair-addr-text');
    els.copyPairBtn = byId('copy-pair-btn');
    els.apkAvailableView = byId('apk-available-view');
    els.apkUnavailableView = byId('apk-unavailable-view');
    els.qrApkImg = byId('qr-apk-img');
    els.apkDownloadLink = byId('apk-download-link');
    els.apkSizeLabel = byId('apk-size-label');
    els.apkUrlText = byId('apk-url-text');
    els.copyApkBtn = byId('copy-apk-btn');

    // Bench Header
    els.benchLightbarChip = byId('bench-lightbar-chip');
    els.benchSlotTag = byId('bench-slot-tag');
    els.benchDeviceName = byId('bench-device-name');
    els.benchStatePill = byId('bench-state-pill');
    els.benchRgbReadout = byId('bench-rgb-readout');
    els.benchRumbleBtn = byId('bench-rumble-btn');
    els.steamHelpBtn = byId('steam-help-btn');

    // Steam Modal
    els.steamModal = byId('steam-modal');
    els.steamModalClose = byId('steam-modal-close');
    els.steamModalOk = byId('steam-modal-ok');

    // DS4 SVG Elements
    els.svgLightbarGlow = byId('svg-lightbar-glow');
    els.svgLightbarCore = byId('svg-lightbar-core');
    els.svgL2Fill = byId('svg-l2-fill');
    els.svgL2Cap = byId('svg-l2-cap');
    els.svgL2Val = byId('svg-l2-val');
    els.svgR2Fill = byId('svg-r2-fill');
    els.svgR2Cap = byId('svg-r2-cap');
    els.svgR2Val = byId('svg-r2-val');

    els.svgBtnL1 = byId('svg-btn-l1');
    els.svgBtnR1 = byId('svg-btn-r1');
    els.svgBtnShare = byId('svg-btn-share');
    els.svgBtnOptions = byId('svg-btn-options');
    els.svgBtnPs = byId('svg-btn-ps');
    els.svgBtnTriangle = byId('svg-btn-triangle');
    els.svgBtnCircle = byId('svg-btn-circle');
    els.svgBtnCross = byId('svg-btn-cross');
    els.svgBtnSquare = byId('svg-btn-square');

    els.svgDpadUp = byId('svg-dpad-up');
    els.svgDpadRight = byId('svg-dpad-right');
    els.svgDpadDown = byId('svg-dpad-down');
    els.svgDpadLeft = byId('svg-dpad-left');
    els.svgDpadNE = byId('svg-dpad-ne');
    els.svgDpadSE = byId('svg-dpad-se');
    els.svgDpadSW = byId('svg-dpad-sw');
    els.svgDpadNW = byId('svg-dpad-nw');

    els.svgStickLGroup = byId('svg-stick-l-group');
    els.svgStickRGroup = byId('svg-stick-r-group');
    els.svgLsVec = byId('svg-ls-vec');
    els.svgLsPuck = byId('svg-ls-puck');
    els.svgLsReadout = byId('svg-ls-readout');
    els.svgRsVec = byId('svg-rs-vec');
    els.svgRsPuck = byId('svg-rs-puck');
    els.svgRsReadout = byId('svg-rs-readout');

    els.svgTouchpadGroup = byId('svg-touchpad-group');
    els.svgTpCoords = byId('svg-tp-coords');
    els.svgF1 = byId('svg-f1');
    els.svgF1X = byId('svg-f1-x');
    els.svgF1Y = byId('svg-f1-y');
    els.svgF1Halo = byId('svg-f1-halo');
    els.svgF1Core = byId('svg-f1-core');
    els.svgF1Tag = byId('svg-f1-tag');
    els.svgF2 = byId('svg-f2');
    els.svgF2X = byId('svg-f2-x');
    els.svgF2Y = byId('svg-f2-y');
    els.svgF2Halo = byId('svg-f2-halo');
    els.svgF2Core = byId('svg-f2-core');
    els.svgF2Tag = byId('svg-f2-tag');

    // IMU & Horizon
    els.barGx = byId('bar-gx');
    els.barGy = byId('bar-gy');
    els.barGz = byId('bar-gz');
    els.valGx = byId('val-gx');
    els.valGy = byId('val-gy');
    els.valGz = byId('val-gz');
    els.barAx = byId('bar-ax');
    els.barAy = byId('bar-ay');
    els.barAz = byId('bar-az');
    els.valAx = byId('val-ax');
    els.valAy = byId('val-ay');
    els.valAz = byId('val-az');

    els.horizonRotor = byId('horizon-rotor');
    els.valPitch = byId('val-pitch');
    els.valRoll = byId('val-roll');

    // Haptics & RTT Sparkline
    els.barRumbleLarge = byId('bar-rumble-large');
    els.valRumbleLarge = byId('val-rumble-large');
    els.barRumbleSmall = byId('bar-rumble-small');
    els.valRumbleSmall = byId('val-rumble-small');

    els.rttCanvas = byId('rtt-canvas');
    els.rttCtx = els.rttCanvas ? els.rttCanvas.getContext('2d') : null;
    els.sparkNow = byId('spark-now');
    els.sparkMin = byId('spark-min');
    els.sparkAvg = byId('spark-avg');
    els.sparkMax = byId('spark-max');
  }

  // ========================================================================
  // BUILD 4 PLAYER RACK SLOT CARDS ONCE (NO PER-FRAME DOM RECREATION)
  // ========================================================================

  function buildSlotRack() {
    els.slotRack.textContent = '';
    slotRefs.length = 0;

    for (let i = 0; i < MAX_SLOTS; i++) {
      const card = document.createElement('div');
      card.className = 'slot-card' + (i === appState.selectedSlot ? ' is-selected' : '');
      card.setAttribute('role', 'option');
      card.setAttribute('tabindex', '0');
      card.setAttribute('aria-selected', i === appState.selectedSlot ? 'true' : 'false');
      card.dataset.slot = String(i);

      // Physical Lightbar Pipe
      const lightbarWell = document.createElement('div');
      lightbarWell.className = 'slot-lightbar-well';
      const lightbarLed = document.createElement('div');
      lightbarLed.className = 'slot-lightbar-led';
      lightbarWell.appendChild(lightbarLed);

      // Top Identity Row
      const topRow = document.createElement('div');
      topRow.className = 'slot-top-row';

      const idGroup = document.createElement('div');
      idGroup.className = 'slot-id-group';

      const numBadge = document.createElement('span');
      numBadge.className = 'slot-num-badge';
      numBadge.textContent = `P${i + 1}`;

      const nameStack = document.createElement('div');
      nameStack.className = 'slot-name-stack';

      const deviceName = document.createElement('span');
      deviceName.className = 'slot-device-name';
      deviceName.textContent = 'Awaiting Handset';

      const ipText = document.createElement('span');
      ipText.className = 'slot-ip mono-val';
      ipText.textContent = 'STANDBY';

      nameStack.appendChild(deviceName);
      nameStack.appendChild(ipText);
      idGroup.appendChild(numBadge);
      idGroup.appendChild(nameStack);

      const rightBadges = document.createElement('div');
      rightBadges.className = 'slot-right-badges';

      const idlePill = document.createElement('span');
      idlePill.className = 'idle-pill';
      idlePill.textContent = 'IDLE';
      idlePill.hidden = true;

      const battPill = document.createElement('span');
      battPill.className = 'battery-pill';
      battPill.hidden = true;

      const battIcon = document.createElement('span');
      battIcon.className = 'batt-icon';
      const battFill = document.createElement('span');
      battFill.className = 'batt-fill';
      battIcon.appendChild(battFill);

      const battText = document.createElement('span');
      battText.className = 'mono-val';
      battText.textContent = '--%';

      battPill.appendChild(battIcon);
      battPill.appendChild(battText);

      rightBadges.appendChild(idlePill);
      rightBadges.appendChild(battPill);

      topRow.appendChild(idGroup);
      topRow.appendChild(rightBadges);

      // Connected Telemetry Block
      const connectedWrap = document.createElement('div');
      connectedWrap.className = 'slot-connected-wrap';
      connectedWrap.style.display = 'none';
      connectedWrap.style.flexDirection = 'column';
      connectedWrap.style.gap = '7px';

      const metricsGrid = document.createElement('div');
      metricsGrid.className = 'slot-metrics-grid';

      const rttCell = createMetricCell('RTT', '--');
      const hzCell = createMetricCell('RATE', '--');
      const jitterCell = createMetricCell('JITTER', '--');
      const lossCell = createMetricCell('LOSS', '--');

      metricsGrid.appendChild(rttCell.cell);
      metricsGrid.appendChild(hzCell.cell);
      metricsGrid.appendChild(jitterCell.cell);
      metricsGrid.appendChild(lossCell.cell);

      const actionsRow = document.createElement('div');
      actionsRow.className = 'slot-actions';

      const rumbleBtn = document.createElement('button');
      rumbleBtn.type = 'button';
      rumbleBtn.className = 'tactile-btn btn-xs';
      rumbleBtn.textContent = 'RUMBLE TEST';
      rumbleBtn.addEventListener('click', (e) => {
        e.stopPropagation();
        triggerRumble(i, rumbleBtn);
      });

      const kickBtn = document.createElement('button');
      kickBtn.type = 'button';
      kickBtn.className = 'tactile-btn btn-xs btn-danger';
      kickBtn.textContent = 'DISCONNECT';
      kickBtn.addEventListener('click', (e) => {
        e.stopPropagation();
        triggerKick(i, kickBtn);
      });

      actionsRow.appendChild(rumbleBtn);
      actionsRow.appendChild(kickBtn);

      connectedWrap.appendChild(metricsGrid);
      connectedWrap.appendChild(actionsRow);

      // Empty Recessed Slot Block
      const emptyBlock = document.createElement('div');
      emptyBlock.className = 'slot-empty-body';
      const emptyLabel = document.createElement('span');
      emptyLabel.className = 'empty-label';
      emptyLabel.textContent = `CH-0${i + 1} // OPEN SLOT`;
      const emptyHint = document.createElement('span');
      emptyHint.className = 'empty-hint';
      emptyHint.textContent = 'SCAN QR';
      emptyBlock.appendChild(emptyLabel);
      emptyBlock.appendChild(emptyHint);

      // Per-Slot Layout Override Selector
      const layoutRow = document.createElement('div');
      layoutRow.className = 'slot-layout-row';

      const layoutLabel = document.createElement('span');
      layoutLabel.className = 'slot-layout-label';
      const overrideDot = document.createElement('span');
      overrideDot.className = 'slot-override-dot';
      const layoutKey = document.createElement('span');
      layoutKey.className = 'engraved-key';
      layoutKey.textContent = 'LAYOUT';
      layoutLabel.appendChild(overrideDot);
      layoutLabel.appendChild(layoutKey);

      const layoutSelect = document.createElement('select');
      layoutSelect.className = 'machined-select slot-layout-select';
      layoutSelect.setAttribute('aria-label', `Controller layout for P${i + 1}`);
      const defaultOpt = document.createElement('option');
      defaultOpt.value = '__global__';
      defaultOpt.textContent = `Global (${appState.activeLayoutName})`;
      layoutSelect.appendChild(defaultOpt);

      layoutSelect.addEventListener('click', (e) => e.stopPropagation());
      layoutSelect.addEventListener('keydown', (e) => e.stopPropagation());
      layoutSelect.addEventListener('change', (e) => {
        e.stopPropagation();
        activateSlotLayout(i, layoutSelect.value, layoutSelect);
      });

      layoutRow.appendChild(layoutLabel);
      layoutRow.appendChild(layoutSelect);

      card.appendChild(lightbarWell);
      card.appendChild(topRow);
      card.appendChild(connectedWrap);
      card.appendChild(emptyBlock);
      card.appendChild(layoutRow);

      const selectHandler = () => selectSlot(i, true);
      card.addEventListener('click', selectHandler);
      card.addEventListener('keydown', (e) => {
        if (e.key === 'Enter' || e.key === ' ') {
          e.preventDefault();
          selectHandler();
        }
      });

      els.slotRack.appendChild(card);

      slotRefs.push({
        card,
        lightbarLed,
        deviceName,
        ipText,
        idlePill,
        battPill,
        battFill,
        battText,
        connectedWrap,
        emptyBlock,
        rttVal: rttCell.val,
        hzVal: hzCell.val,
        jitterVal: jitterCell.val,
        lossVal: lossCell.val,
        rumbleBtn,
        kickBtn,
        layoutRow,
        layoutSelect,
      });
    }
  }

  function createMetricCell(label, initialVal) {
    const cell = document.createElement('div');
    cell.className = 'metric-cell';
    const k = document.createElement('span');
    k.className = 'metric-k';
    k.textContent = label;
    const val = document.createElement('span');
    val.className = 'metric-v';
    val.textContent = initialVal;
    cell.appendChild(k);
    cell.appendChild(val);
    return { cell, val };
  }

  function selectSlot(index, manual = false) {
    const clamped = clampInt(index, 0, MAX_SLOTS - 1);
    if (manual) appState.userSelectedSlot = true;
    if (appState.selectedSlot === clamped) return;

    appState.selectedSlot = clamped;
    for (let i = 0; i < slotRefs.length; i++) {
      const selected = i === clamped;
      slotRefs[i].card.classList.toggle('is-selected', selected);
      slotRefs[i].card.setAttribute('aria-selected', selected ? 'true' : 'false');
    }
    appState.dirtyBench = true;
    appState.dirtySparkline = true;
  }

  // ========================================================================
  // HTTP API INTERACTIONS
  // ========================================================================

  async function fetchInitialStatus() {
    try {
      const resp = await fetch('/api/status', { cache: 'no-store' });
      if (!resp.ok) throw new Error(`HTTP ${resp.status}`);
      const data = await resp.json();
      applyStatusSnapshot(data);
    } catch (err) {
      // Retry gently if server is still warming up
      setTimeout(fetchInitialStatus, 2500);
    }
  }

  function applyStatusSnapshot(data) {
    if (!data || typeof data !== 'object') return;

    if (data.host_name) {
      appState.hostName = String(data.host_name);
      els.hostName.textContent = appState.hostName;
    }
    if (typeof data.udp_port === 'number') {
      appState.udpPort = data.udp_port;
      els.udpPortLabel.textContent = `:${appState.udpPort}`;
    }
    if (typeof data.discovery_port === 'number') {
      appState.discoveryPort = data.discovery_port;
      els.discoveryPortLabel.textContent = `:${appState.discoveryPort}`;
    }
    if (typeof data.http_port === 'number') {
      appState.httpPort = data.http_port;
    }

    updateVigemUI(Boolean(data.vigem_ready), data.vigem_mode, data.vigem_error);
    updateApkUI(Boolean(data.apk_available), Number(data.apk_size_bytes || 0));

    // Populate LAN IPv4 Interface Selector
    if (Array.isArray(data.ips)) {
      appState.ips = data.ips;
      populateIpSelector(data.ips, data.selected_ip);
    }

    if (Array.isArray(data.slots)) {
      ingestSlots(data.slots, false);
    }

    syncLayoutMetaFromServer(data);

    refreshQrCodes();
    flushRender();
  }

  function populateIpSelector(ips, preferredIp) {
    const prevSelected = appState.selectedIp;
    els.ipSelect.textContent = '';

    const normalized = ips.length > 0
      ? ips
      : [{ ip: window.location.hostname || '127.0.0.1', label: 'Host', preferred: true }];

    let targetIp = prevSelected;
    const hasPrev = normalized.some((item) => item.ip === prevSelected);
    if (!hasPrev) {
      const prefEntry = normalized.find((item) => item.ip === preferredIp)
        || normalized.find((item) => item.preferred)
        || normalized[0];
      targetIp = prefEntry.ip;
    }

    for (const item of normalized) {
      const opt = document.createElement('option');
      opt.value = item.ip;
      const lbl = item.label ? `${item.label} — ${item.ip}` : item.ip;
      opt.textContent = lbl;
      if (item.ip === targetIp) opt.selected = true;
      els.ipSelect.appendChild(opt);
    }

    appState.selectedIp = targetIp;
  }

  function refreshQrCodes() {
    const ip = appState.selectedIp || window.location.hostname || '127.0.0.1';
    const pairUri = `phonepad://${ip}:${appState.udpPort}`;
    const pairAddr = `${ip}:${appState.udpPort}`;

    els.pairAddrText.textContent = pairAddr;
    els.qrPairImg.src = `/api/qr.svg?data=${encodeURIComponent(pairUri)}`;

    const apkUrl = `http://${ip}:${appState.httpPort}/download/phonepad.apk`;
    els.apkUrlText.textContent = apkUrl;
    if (appState.apkAvailable) {
      els.qrApkImg.src = `/api/qr.svg?data=${encodeURIComponent(apkUrl)}`;
    }
  }

  function updateVigemUI(ready, mode, errorDetail) {
    appState.vigemReady = ready;
    appState.vigemMode = mode || (ready ? 'vigem' : 'mock');
    if (errorDetail !== undefined) appState.vigemError = errorDetail;

    els.vigemPill.classList.toggle('is-ready', ready);
    els.vigemPill.classList.toggle('is-mock', !ready);
    els.vigemLed.className = ready ? 'status-led led-mint' : 'status-led led-amber pulse';

    if (ready) {
      els.vigemText.textContent = 'ViGEmBus ACTIVE';
      els.vigemPill.title = 'ViGEmBus driver active — native virtual DualShock 4 emulation ready';
      els.mockBanner.hidden = true;
    } else {
      els.vigemText.textContent = 'MOCK MODE — Run scripts/setup_windows.ps1';
      els.vigemPill.title = appState.vigemError
        ? `Mock mode: ${appState.vigemError}`
        : 'ViGEmBus not detected. Click to toggle setup details.';
      els.mockBanner.hidden = false;
      els.vigemErrorDetail.textContent = appState.vigemError
        ? `Detail: ${appState.vigemError}`
        : '';
    }
  }

  function updateApkUI(available, sizeBytes) {
    const changed = appState.apkAvailable !== available;
    appState.apkAvailable = available;
    if (sizeBytes > 0) appState.apkSizeBytes = sizeBytes;

    els.apkTabDot.classList.toggle('ready', available);
    els.apkAvailableView.hidden = !available;
    els.apkUnavailableView.hidden = available;

    if (available && appState.apkSizeBytes > 0) {
      els.apkSizeLabel.textContent = formatBytes(appState.apkSizeBytes);
    } else if (available) {
      els.apkSizeLabel.textContent = 'READY';
    }

    if (changed && available) {
      refreshQrCodes();
    }
  }

  async function triggerRumble(slotIndex, btnEl) {
    const slot = appState.slots[slotIndex];
    if (!slot || !slot.connected) return;

    const card = slotRefs[slotIndex]?.card;
    if (btnEl) btnEl.classList.add('is-pulsing');
    if (card) {
      card.classList.remove('is-rumbling');
      void card.offsetWidth; // restart crisp vibration cue
      card.classList.add('is-rumbling');
    }

    try {
      await fetch(`/api/slot/${slotIndex}/rumble`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ large: 200, small: 140, duration_ms: 350 }),
      });
    } catch (_) {
      // Ignore transient network errors
    } finally {
      setTimeout(() => {
        if (btnEl) btnEl.classList.remove('is-pulsing');
        if (card) card.classList.remove('is-rumbling');
      }, 360);
    }
  }

  async function triggerKick(slotIndex, btnEl) {
    const slot = appState.slots[slotIndex];
    if (!slot || !slot.connected) return;

    if (btnEl) btnEl.disabled = true;
    try {
      await fetch(`/api/slot/${slotIndex}/kick`, { method: 'POST' });
    } catch (_) {
      // Ignore transient network errors
    } finally {
      setTimeout(() => {
        if (btnEl) btnEl.disabled = false;
      }, 300);
    }
  }

  // ========================================================================
  // WEBSOCKET CLIENT WITH EXPONENTIAL BACKOFF
  // ========================================================================

  let ws = null;
  let wsRetryDelayMs = 500;
  let wsReconnectTimer = null;

  function setWsIndicator(state) {
    appState.wsState = state;
    if (state === 'live') {
      els.wsLed.className = 'status-led led-mint';
      els.wsText.textContent = 'WS LIVE';
    } else if (state === 'reconnecting') {
      els.wsLed.className = 'status-led led-amber pulse';
      els.wsText.textContent = 'RECONNECTING';
    } else {
      els.wsLed.className = 'status-led led-coral';
      els.wsText.textContent = 'WS OFFLINE';
    }
  }

  function connectWebSocket() {
    if (wsReconnectTimer) {
      clearTimeout(wsReconnectTimer);
      wsReconnectTimer = null;
    }

    const proto = window.location.protocol === 'https:' ? 'wss://' : 'ws://';
    const url = `${proto}${window.location.host}/ws`;

    try {
      ws = new WebSocket(url);
    } catch (_) {
      scheduleReconnect();
      return;
    }

    ws.onopen = () => {
      wsRetryDelayMs = 500;
      setWsIndicator('live');
      // Sync metadata like IPs/APK status on reconnect
      fetchInitialStatus();
    };

    ws.onmessage = (event) => {
      try {
        const msg = JSON.parse(event.data);
        if (!msg || msg.type !== 'telemetry') return;

        if (typeof msg.vigem_ready === 'boolean' && msg.vigem_ready !== appState.vigemReady) {
          updateVigemUI(msg.vigem_ready, msg.vigem_mode);
        }
        if (typeof msg.apk_available === 'boolean' && msg.apk_available !== appState.apkAvailable) {
          updateApkUI(msg.apk_available, appState.apkSizeBytes);
        }
        if (Array.isArray(msg.slots)) {
          ingestSlots(msg.slots, true);
        }
        syncLayoutMetaFromServer(msg);
      } catch (_) {
        // Ignore malformed frame
      }
    };

    ws.onerror = () => {
      // onclose will handle backoff scheduling
    };

    ws.onclose = () => {
      ws = null;
      scheduleReconnect();
    };
  }

  function scheduleReconnect() {
    setWsIndicator('reconnecting');
    const delay = wsRetryDelayMs;
    wsRetryDelayMs = Math.min(wsRetryDelayMs * 2, 5000);
    wsReconnectTimer = setTimeout(connectWebSocket, delay);
  }

  function ingestSlots(incoming, recordRttSample) {
    const bySlot = new Map();
    for (const s of incoming) {
      if (s && typeof s.slot === 'number' && s.slot >= 0 && s.slot < MAX_SLOTS) {
        bySlot.set(s.slot, s);
      }
    }

    let firstConnected = -1;

    for (let i = 0; i < MAX_SLOTS; i++) {
      const prevConnected = appState.slots[i].connected;
      const raw = bySlot.get(i);
      const next = raw ? normalizeSlot(raw, i) : makeEmptySlot(i);
      appState.slots[i] = next;

      if (next.connected && firstConnected === -1) {
        firstConnected = i;
      }

      if (recordRttSample) {
        const hist = appState.rttHistory[i];
        if (next.connected && Number.isFinite(next.rtt_ms)) {
          hist.push(Math.max(0, next.rtt_ms));
          if (hist.length > SPARKLINE_LIMIT) hist.shift();
        } else if (!next.connected && prevConnected) {
          hist.length = 0;
        }
      }
    }

    // Auto-focus first connected slot once if user hasn't manually chosen one
    if (
      !appState.userSelectedSlot &&
      !appState.slots[appState.selectedSlot].connected &&
      firstConnected !== -1
    ) {
      selectSlot(firstConnected, false);
    }

    appState.dirtySlots = true;
    appState.dirtyBench = true;
    if (recordRttSample) {
      appState.dirtySparkline = true;
    }
  }

  function normalizeSlot(raw, index) {
    const defRgb = DEFAULT_LIGHTBARS[index % DEFAULT_LIGHTBARS.length];
    const lb = Array.isArray(raw.lightbar) && raw.lightbar.length === 3
      ? [clampInt(raw.lightbar[0], 0, 255), clampInt(raw.lightbar[1], 0, 255), clampInt(raw.lightbar[2], 0, 255)]
      : defRgb.slice();

    const rmb = Array.isArray(raw.rumble) && raw.rumble.length >= 2
      ? [clampInt(raw.rumble[0], 0, 255), clampInt(raw.rumble[1], 0, 255)]
      : [0, 0];

    const st = raw.state || {};
    const touchRaw = Array.isArray(st.touch) ? st.touch : [];

    return {
      slot: index,
      connected: Boolean(raw.connected),
      idle: Boolean(raw.idle),
      client_id: Number(raw.client_id || 0),
      device_name: String(raw.device_name || ''),
      ip: String(raw.ip || ''),
      battery_pct: raw.battery_pct == null ? 255 : Number(raw.battery_pct),
      rtt_ms: Number(raw.rtt_ms || 0),
      hz: Number(raw.hz || 0),
      jitter_ms: Number(raw.jitter_ms || 0),
      packet_loss_pct: Number(raw.packet_loss_pct || 0),
      lightbar: lb,
      rumble: rmb,
      state: {
        lx: clampInt(st.lx ?? 128, 0, 255),
        ly: clampInt(st.ly ?? 128, 0, 255),
        rx: clampInt(st.rx ?? 128, 0, 255),
        ry: clampInt(st.ry ?? 128, 0, 255),
        l2: clampInt(st.l2 ?? 0, 0, 255),
        r2: clampInt(st.r2 ?? 0, 0, 255),
        dpad: st.dpad != null ? clampInt(st.dpad, 0, 8) : ((Number(st.buttons ?? 8)) & 0x0f),
        buttons: Number(st.buttons ?? 8),
        special: Number(st.special ?? 0),
        gyro: Array.isArray(st.gyro) && st.gyro.length >= 3
          ? [Number(st.gyro[0]) || 0, Number(st.gyro[1]) || 0, Number(st.gyro[2]) || 0]
          : [0, 0, 0],
        accel: Array.isArray(st.accel) && st.accel.length >= 3
          ? [Number(st.accel[0]) || 0, Number(st.accel[1]) || 0, Number(st.accel[2]) || 0]
          : [0, 0, 8192],
        touch: [
          normalizeTouch(touchRaw[0]),
          normalizeTouch(touchRaw[1]),
        ],
      },
    };
  }

  function normalizeTouch(t) {
    if (!t || typeof t !== 'object') {
      return { active: false, id: 0, x: 0, y: 0 };
    }
    return {
      active: Boolean(t.active),
      id: Number(t.id || 0),
      x: clampInt(t.x ?? 0, 0, TP_MAX_X),
      y: clampInt(t.y ?? 0, 0, TP_MAX_Y),
    };
  }

  // ========================================================================
  // 60FPS REQUESTANIMATIONFRAME RENDER LOOP
  // ========================================================================

  function flushRender() {
    if (appState.dirtySlots) {
      renderPlayerRack();
      appState.dirtySlots = false;
    }

    if (appState.dirtyBench) {
      renderBench();
      appState.dirtyBench = false;
    }

    if (appState.dirtySparkline) {
      renderRttSparkline();
      appState.dirtySparkline = false;
    }
  }

  function renderLoop() {
    flushRender();
    requestAnimationFrame(renderLoop);
  }

  function renderPlayerRack() {
    let onlineCount = 0;

    for (let i = 0; i < MAX_SLOTS; i++) {
      const slot = appState.slots[i];
      const ref = slotRefs[i];
      const [r, g, b] = slot.lightbar;

      if (slot.connected) {
        onlineCount++;
        ref.lightbarLed.style.backgroundColor = `rgb(${r}, ${g}, ${b})`;
        ref.lightbarLed.style.boxShadow = `0 0 10px rgba(${r}, ${g}, ${b}, 0.72)`;
        ref.lightbarLed.style.opacity = slot.idle ? '0.55' : '1';

        ref.deviceName.textContent = slot.device_name || `Handset #${slot.client_id || i + 1}`;
        ref.ipText.textContent = slot.ip || 'LAN UDP';

        ref.idlePill.hidden = !slot.idle;

        const hasBattery = Number.isFinite(slot.battery_pct) && slot.battery_pct >= 0 && slot.battery_pct <= 100;
        ref.battPill.hidden = !hasBattery;
        if (hasBattery) {
          const pct = Math.round(slot.battery_pct);
          ref.battText.textContent = `${pct}%`;
          ref.battFill.style.width = `${pct}%`;
          ref.battFill.style.backgroundColor =
            pct <= 15 ? 'var(--sem-coral)' : pct <= 35 ? 'var(--sem-amber)' : 'var(--sem-mint)';
        }

        ref.rttVal.textContent = `${slot.rtt_ms.toFixed(1)}ms`;
        ref.rttVal.className = `metric-v ${latencyClass(slot.rtt_ms)}`;
        ref.hzVal.textContent = `${Math.round(slot.hz)}Hz`;
        ref.jitterVal.textContent = `${slot.jitter_ms.toFixed(1)}ms`;
        ref.lossVal.textContent = `${slot.packet_loss_pct.toFixed(1)}%`;
        ref.lossVal.className = `metric-v ${slot.packet_loss_pct > 2 ? 'lat-coral' : slot.packet_loss_pct > 0.3 ? 'lat-amber' : ''}`;

        ref.connectedWrap.style.display = 'flex';
        ref.emptyBlock.style.display = 'none';
      } else {
        ref.lightbarLed.style.backgroundColor = `rgba(${r}, ${g}, ${b}, 0.18)`;
        ref.lightbarLed.style.boxShadow = 'none';
        ref.lightbarLed.style.opacity = '0.5';

        ref.deviceName.textContent = 'Awaiting Handset';
        ref.ipText.textContent = 'STANDBY';
        ref.idlePill.hidden = true;
        ref.battPill.hidden = true;

        ref.connectedWrap.style.display = 'none';
        ref.emptyBlock.style.display = 'flex';
      }
    }

    els.onlineCounter.textContent = `${onlineCount} / ${MAX_SLOTS} ONLINE`;
  }

  function renderBench() {
    const slot = appState.slots[appState.selectedSlot] || makeEmptySlot(0);
    const st = slot.state;
    const [r, g, b] = slot.lightbar;
    const rgbStr = `rgb(${r}, ${g}, ${b})`;

    // Header Identity
    els.benchSlotTag.textContent = `P${slot.slot + 1}`;
    els.benchDeviceName.textContent = slot.connected
      ? (slot.device_name || `Handset #${slot.client_id || slot.slot + 1}`)
      : 'Awaiting Handset';
    els.benchRgbReadout.textContent = `RGB(${r}, ${g}, ${b})`;
    els.benchRumbleBtn.disabled = !slot.connected;

    if (!slot.connected) {
      els.benchStatePill.textContent = 'OFFLINE';
      els.benchStatePill.className = 'state-pill state-offline';
    } else if (slot.idle) {
      els.benchStatePill.textContent = 'IDLE';
      els.benchStatePill.className = 'state-pill state-idle';
    } else {
      els.benchStatePill.textContent = 'ACTIVE';
      els.benchStatePill.className = 'state-pill state-live';
    }

    // Lightbar chip + SVG Lightbar Pipe
    els.benchLightbarChip.style.backgroundColor = rgbStr;
    els.benchLightbarChip.style.boxShadow = slot.connected
      ? `0 0 12px rgba(${r}, ${g}, ${b}, 0.7)`
      : 'none';
    els.benchLightbarChip.style.opacity = slot.connected ? '1' : '0.32';

    els.svgLightbarCore.setAttribute('fill', rgbStr);
    els.svgLightbarGlow.setAttribute('fill', rgbStr);
    els.svgLightbarCore.setAttribute('opacity', slot.connected ? '1' : '0.28');
    els.svgLightbarGlow.setAttribute('opacity', slot.connected ? (slot.idle ? '0.28' : '0.62') : '0');

    // Triggers L2 / R2 (Analog 0..255 + digital bit fallback)
    const buttons = st.buttons;
    const special = st.special;
    const l2Eff = st.l2 > 0 ? st.l2 : ((buttons & BTN_L2_DIG) ? 255 : 0);
    const r2Eff = st.r2 > 0 ? st.r2 : ((buttons & BTN_R2_DIG) ? 255 : 0);
    updateTriggerBar(els.svgL2Fill, els.svgL2Cap, els.svgL2Val, l2Eff);
    updateTriggerBar(els.svgR2Fill, els.svgR2Cap, els.svgR2Val, r2Eff);

    // Bumpers, Share, Options, PS, Face Buttons
    setPressed(els.svgBtnL1, Boolean(buttons & BTN_L1));
    setPressed(els.svgBtnR1, Boolean(buttons & BTN_R1));
    setPressed(els.svgBtnShare, Boolean(buttons & BTN_SHARE));
    setPressed(els.svgBtnOptions, Boolean(buttons & BTN_OPTIONS));
    setPressed(els.svgBtnPs, Boolean(special & SPEC_PS));

    setPressed(els.svgBtnTriangle, Boolean(buttons & BTN_TRIANGLE));
    setPressed(els.svgBtnCircle, Boolean(buttons & BTN_CIRCLE));
    setPressed(els.svgBtnCross, Boolean(buttons & BTN_CROSS));
    setPressed(els.svgBtnSquare, Boolean(buttons & BTN_SQUARE));

    // 8-way D-Pad (0=N, 1=NE, 2=E, 3=SE, 4=S, 5=SW, 6=W, 7=NW, 8=NONE)
    const dpad = st.dpad;
    setPressed(els.svgDpadUp, dpad === 0 || dpad === 1 || dpad === 7);
    setPressed(els.svgDpadRight, dpad === 1 || dpad === 2 || dpad === 3);
    setPressed(els.svgDpadDown, dpad === 3 || dpad === 4 || dpad === 5);
    setPressed(els.svgDpadLeft, dpad === 5 || dpad === 6 || dpad === 7);
    setPressed(els.svgDpadNE, dpad === 1);
    setPressed(els.svgDpadSE, dpad === 3);
    setPressed(els.svgDpadSW, dpad === 5);
    setPressed(els.svgDpadNW, dpad === 7);

    // Analog Sticks + L3/R3 Click
    updateStick(
      318,
      308,
      st.lx,
      st.ly,
      Boolean(buttons & BTN_L3),
      els.svgStickLGroup,
      els.svgLsVec,
      els.svgLsPuck,
      els.svgLsReadout
    );
    updateStick(
      542,
      308,
      st.rx,
      st.ry,
      Boolean(buttons & BTN_R3),
      els.svgStickRGroup,
      els.svgRsVec,
      els.svgRsPuck,
      els.svgRsReadout
    );

    // Multi-Touch Capacitive Touchpad
    els.svgTouchpadGroup.classList.toggle('is-clicked', Boolean(special & SPEC_TP_CLICK));
    const f1 = st.touch[0];
    const f2 = st.touch[1];
    updateTouchFinger(f1, els.svgF1, els.svgF1X, els.svgF1Y, els.svgF1Halo, els.svgF1Core, els.svgF1Tag, 'F1');
    updateTouchFinger(f2, els.svgF2, els.svgF2X, els.svgF2Y, els.svgF2Halo, els.svgF2Core, els.svgF2Tag, 'F2');

    const f1Str = f1.active ? `${String(f1.x).padStart(4, ' ')},${String(f1.y).padStart(3, ' ')}` : '--,--';
    const f2Str = f2.active ? `${String(f2.x).padStart(4, ' ')},${String(f2.y).padStart(3, ' ')}` : '--,--';
    els.svgTpCoords.textContent = `F1 ${f1Str}   ·   F2 ${f2Str}`;

    // 6-Axis IMU (Gyro: 16 counts per deg/s, Accel: 8192 counts per g)
    const gx = st.gyro[0] / 16.0;
    const gy = st.gyro[1] / 16.0;
    const gz = st.gyro[2] / 16.0;
    updateBiMeter(els.barGx, els.valGx, gx, 250, 1);
    updateBiMeter(els.barGy, els.valGy, gy, 250, 1);
    updateBiMeter(els.barGz, els.valGz, gz, 250, 1);

    const ax = st.accel[0] / 8192.0;
    const ay = st.accel[1] / 8192.0;
    const az = st.accel[2] / 8192.0;
    updateBiMeter(els.barAx, els.valAx, ax, 2.0, 2);
    updateBiMeter(els.barAy, els.valAy, ay, 2.0, 2);
    updateBiMeter(els.barAz, els.valAz, az, 2.0, 2);

    // 2D Pitch / Roll Artificial Horizon from Accel
    const accelMag = Math.hypot(ax, ay, az);
    let pitchDeg = 0;
    let rollDeg = 0;
    if (accelMag > 0.05) {
      pitchDeg = Math.atan2(ay, Math.hypot(ax, az)) * (180 / Math.PI);
      rollDeg = Math.atan2(ax, az) * (180 / Math.PI);
    }
    const pitchShift = clamp(pitchDeg, -48, 48) * 0.92;
    els.horizonRotor.setAttribute(
      'transform',
      `translate(75 75) rotate(${(-rollDeg).toFixed(2)}) translate(0 ${pitchShift.toFixed(2)})`
    );
    els.valPitch.textContent = `${formatSigned(pitchDeg, 1)}°`;
    els.valRoll.textContent = `${formatSigned(rollDeg, 1)}°`;

    // Haptic Rumble Output Bars
    const [rLarge, rSmall] = slot.rumble;
    els.barRumbleLarge.style.width = `${((rLarge / 255) * 100).toFixed(1)}%`;
    els.valRumbleLarge.textContent = String(rLarge).padStart(3, '0');
    els.barRumbleSmall.style.width = `${((rSmall / 255) * 100).toFixed(1)}%`;
    els.valRumbleSmall.textContent = String(rSmall).padStart(3, '0');
  }

  function updateTriggerBar(fillEl, capEl, valEl, value) {
    const maxH = 84;
    const h = (value / 255) * maxH;
    const y = 130 - h;
    fillEl.setAttribute('y', y.toFixed(1));
    fillEl.setAttribute('height', h.toFixed(1));
    capEl.setAttribute('y', Math.max(46, y - 1).toFixed(1));
    capEl.setAttribute('opacity', value > 2 ? '1' : '0');
    valEl.textContent = String(value).padStart(3, '0');
  }

  function updateStick(cx, cy, rawX, rawY, clicked, groupEl, vecEl, puckEl, readoutEl) {
    groupEl.classList.toggle('is-clicked', clicked);

    let nx = clamp((rawX - 128) / 127, -1, 1);
    let ny = clamp((rawY - 128) / 127, -1, 1);

    // Clamp visual puck travel to circular bowl radius
    let vx = nx;
    let vy = ny;
    const mag = Math.hypot(vx, vy);
    if (mag > 1) {
      vx /= mag;
      vy /= mag;
    }

    const px = cx + vx * STICK_MAX_TRAVEL;
    const py = cy + vy * STICK_MAX_TRAVEL;

    vecEl.setAttribute('x2', px.toFixed(2));
    vecEl.setAttribute('y2', py.toFixed(2));
    puckEl.setAttribute('transform', `translate(${px.toFixed(2)}, ${py.toFixed(2)})`);

    // Display intuitive Y (+1 up, -1 down)
    const dispY = Math.abs(ny) < 0.005 ? 0 : -ny;
    const dispX = Math.abs(nx) < 0.005 ? 0 : nx;
    readoutEl.textContent = `X ${formatSigned(dispX, 2)}  Y ${formatSigned(dispY, 2)}`;
  }

  function updateTouchFinger(finger, groupEl, lineX, lineY, halo, core, tag, label) {
    if (!finger.active) {
      groupEl.setAttribute('opacity', '0');
      return;
    }

    const sx = TP_X + (finger.x / TP_MAX_X) * TP_W;
    const sy = TP_Y + (finger.y / TP_MAX_Y) * TP_H;

    groupEl.setAttribute('opacity', '1');
    lineX.setAttribute('y1', sy.toFixed(1));
    lineX.setAttribute('y2', sy.toFixed(1));
    lineY.setAttribute('x1', sx.toFixed(1));
    lineY.setAttribute('x2', sx.toFixed(1));

    halo.setAttribute('cx', sx.toFixed(1));
    halo.setAttribute('cy', sy.toFixed(1));
    core.setAttribute('cx', sx.toFixed(1));
    core.setAttribute('cy', sy.toFixed(1));

    const tagX = sx > TP_X + TP_W - 34 ? sx - 28 : sx + 18;
    const tagY = sy < TP_Y + 20 ? sy + 18 : sy - 8;
    tag.setAttribute('x', tagX.toFixed(1));
    tag.setAttribute('y', tagY.toFixed(1));
    tag.textContent = `${label}`;
  }

  function updateBiMeter(barEl, valEl, value, maxAbs, decimals) {
    const norm = clamp(value / maxAbs, -1, 1);
    const pct = Math.abs(norm) * 50;
    if (norm >= 0) {
      barEl.style.left = '50%';
      barEl.style.width = `${pct.toFixed(2)}%`;
    } else {
      barEl.style.left = `${(50 - pct).toFixed(2)}%`;
      barEl.style.width = `${pct.toFixed(2)}%`;
    }
    valEl.textContent = formatSigned(value, decimals);
  }

  function setPressed(el, active) {
    if (el) el.classList.toggle('is-pressed', active);
  }

  // ========================================================================
  // ROLLING 60-SAMPLE RTT SPARKLINE CANVAS
  // ========================================================================

  function renderRttSparkline() {
    const canvas = els.rttCanvas;
    const ctx = els.rttCtx;
    if (!canvas || !ctx) return;

    const rect = canvas.getBoundingClientRect();
    const cssW = Math.max(120, Math.round(rect.width || 260));
    const cssH = Math.max(48, Math.round(rect.height || 60));
    const dpr = Math.min(window.devicePixelRatio || 1, 2);

    if (canvas.width !== cssW * dpr || canvas.height !== cssH * dpr) {
      canvas.width = cssW * dpr;
      canvas.height = cssH * dpr;
    }

    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, cssW, cssH);

    const hist = appState.rttHistory[appState.selectedSlot] || [];
    const padT = 6;
    const padB = 6;
    const padL = 2;
    const padR = 4;
    const plotW = cssW - padL - padR;
    const plotH = cssH - padT - padB;

    // Subtle vertical technical gridlines
    ctx.strokeStyle = 'rgba(255, 255, 255, 0.04)';
    ctx.lineWidth = 1;
    for (let g = 1; g < 6; g++) {
      const gx = padL + (plotW / 6) * g;
      ctx.beginPath();
      ctx.moveTo(gx, padT);
      ctx.lineTo(gx, cssH - padB);
      ctx.stroke();
    }

    if (hist.length === 0) {
      // Empty baseline
      ctx.strokeStyle = '#262B34';
      ctx.setLineDash([3, 4]);
      ctx.beginPath();
      ctx.moveTo(padL, cssH - padB);
      ctx.lineTo(cssW - padR, cssH - padB);
      ctx.stroke();
      ctx.setLineDash([]);

      els.sparkNow.textContent = '-- ms';
      els.sparkNow.className = 'mono-val spark-now';
      els.sparkMin.textContent = '--';
      els.sparkAvg.textContent = '--';
      els.sparkMax.textContent = '--';
      return;
    }

    let minV = Infinity;
    let maxV = 0;
    let sumV = 0;
    for (let i = 0; i < hist.length; i++) {
      const v = hist[i];
      if (v < minV) minV = v;
      if (v > maxV) maxV = v;
      sumV += v;
    }
    const avgV = sumV / hist.length;
    const nowV = hist[hist.length - 1];

    const yMax = Math.max(20, Math.ceil(maxV * 1.25));

    // 12ms and 28ms semantic threshold lines
    drawThresholdLine(ctx, 12, yMax, padL, padT, plotW, plotH, 'rgba(245, 158, 11, 0.28)');
    if (yMax >= 30) {
      drawThresholdLine(ctx, 28, yMax, padL, padT, plotW, plotH, 'rgba(244, 63, 94, 0.3)');
    }

    const strokeColor = latencyColor(nowV);
    const fillColor = latencyFill(nowV);

    const stepX = plotW / (SPARKLINE_LIMIT - 1);
    const startIdx = SPARKLINE_LIMIT - hist.length;

    // Area gradient fill
    const grad = ctx.createLinearGradient(0, padT, 0, cssH - padB);
    grad.addColorStop(0, fillColor);
    grad.addColorStop(1, 'rgba(11, 12, 14, 0)');

    ctx.beginPath();
    for (let i = 0; i < hist.length; i++) {
      const x = padL + (startIdx + i) * stepX;
      const y = padT + plotH - clamp(hist[i] / yMax, 0, 1) * plotH;
      if (i === 0) ctx.moveTo(x, y);
      else ctx.lineTo(x, y);
    }
    const lastX = padL + (startIdx + hist.length - 1) * stepX;
    const firstX = padL + startIdx * stepX;
    ctx.lineTo(lastX, cssH - padB);
    ctx.lineTo(firstX, cssH - padB);
    ctx.closePath();
    ctx.fillStyle = grad;
    ctx.fill();

    // Crisp Signal Trace
    ctx.beginPath();
    let headY = cssH - padB;
    for (let i = 0; i < hist.length; i++) {
      const x = padL + (startIdx + i) * stepX;
      const y = padT + plotH - clamp(hist[i] / yMax, 0, 1) * plotH;
      if (i === 0) ctx.moveTo(x, y);
      else ctx.lineTo(x, y);
      headY = y;
    }
    ctx.strokeStyle = strokeColor;
    ctx.lineWidth = 1.7;
    ctx.lineJoin = 'round';
    ctx.stroke();

    // Glowing Active Sample Dot
    ctx.beginPath();
    ctx.arc(lastX, headY, 2.8, 0, Math.PI * 2);
    ctx.fillStyle = strokeColor;
    ctx.fill();

    els.sparkNow.textContent = `${nowV.toFixed(1)} ms`;
    els.sparkNow.className = `mono-val spark-now ${latencyClass(nowV)}`;
    els.sparkMin.textContent = `${minV.toFixed(1)}ms`;
    els.sparkAvg.textContent = `${avgV.toFixed(1)}ms`;
    els.sparkMax.textContent = `${maxV.toFixed(1)}ms`;
  }

  function drawThresholdLine(ctx, ms, yMax, padL, padT, plotW, plotH, color) {
    if (ms >= yMax) return;
    const y = padT + plotH - (ms / yMax) * plotH;
    ctx.save();
    ctx.strokeStyle = color;
    ctx.lineWidth = 1;
    ctx.setLineDash([3, 3]);
    ctx.beginPath();
    ctx.moveTo(padL, y);
    ctx.lineTo(padL + plotW, y);
    ctx.stroke();
    ctx.restore();
  }

  // ========================================================================
  // UI EVENT WIRING (TABS, COPY, MODAL, RESIZE)
  // ========================================================================

  function wireControls() {
    // LAN Interface Selector
    els.ipSelect.addEventListener('change', () => {
      appState.selectedIp = els.ipSelect.value;
      refreshQrCodes();
    });

    // ViGEm pill toggles visibility of mock banner when in mock mode
    els.vigemPill.addEventListener('click', () => {
      if (appState.vigemReady === false) {
        els.mockBanner.hidden = !els.mockBanner.hidden;
      }
    });

    // Copy setup command
    els.copySetupBtn.addEventListener('click', () => {
      copyTextWithFeedback('.\\scripts\\setup_windows.ps1', els.copySetupBtn, 'COPY CMD');
    });

    // QR Bay Tabs
    els.tabPair.addEventListener('click', () => setQrTab('pair'));
    els.tabApk.addEventListener('click', () => setQrTab('apk'));

    // Copy Pairing / APK URIs
    els.copyPairBtn.addEventListener('click', () => {
      copyTextWithFeedback(els.pairAddrText.textContent || '', els.copyPairBtn, 'COPY');
    });
    els.copyApkBtn.addEventListener('click', () => {
      copyTextWithFeedback(els.apkUrlText.textContent || '', els.copyApkBtn, 'COPY');
    });

    // Bench Rumble Trigger
    els.benchRumbleBtn.addEventListener('click', () => {
      triggerRumble(appState.selectedSlot, els.benchRumbleBtn);
    });

    // Steam Input Setup Modal
    const openModal = () => {
      els.steamModal.hidden = false;
      els.steamModalClose.focus();
    };
    const closeModal = () => {
      els.steamModal.hidden = true;
      els.steamHelpBtn.focus();
    };

    els.steamHelpBtn.addEventListener('click', openModal);
    els.steamModalClose.addEventListener('click', closeModal);
    els.steamModalOk.addEventListener('click', closeModal);
    els.steamModal.addEventListener('click', (e) => {
      if (e.target === els.steamModal) closeModal();
    });
    window.addEventListener('keydown', (e) => {
      if (e.key === 'Escape' && !els.steamModal.hidden) {
        closeModal();
      }
    });

    // Redraw sparkline cleanly on window resize
    window.addEventListener('resize', () => {
      appState.dirtySparkline = true;
      if (appState.mode === 'designer' && designerState.viewMode === 'visual') {
        renderDesignerCanvas();
      }
    });

    wireDesignerControls();
  }

  // ========================================================================
  // CONSOLE MODE SWITCHER & LAYOUT API / PER-SLOT SYNC
  // ========================================================================

  function setConsoleMode(mode) {
    const isDesigner = mode === 'designer';
    appState.mode = isDesigner ? 'designer' : 'bench';

    els.modeBenchBtn.classList.toggle('active', !isDesigner);
    els.modeBenchBtn.setAttribute('aria-selected', !isDesigner ? 'true' : 'false');
    els.modeDesignerBtn.classList.toggle('active', isDesigner);
    els.modeDesignerBtn.setAttribute('aria-selected', isDesigner ? 'true' : 'false');

    els.benchView.hidden = isDesigner;
    els.designerView.hidden = !isDesigner;

    if (isDesigner) {
      if (!designerState.draft && appState.layouts.length > 0) {
        loadLayoutIntoDesigner(appState.activeLayoutId || appState.layouts[0].id);
      } else if (!designerState.draft) {
        fetchLayouts();
      }
      requestAnimationFrame(() => {
        if (designerState.viewMode === 'visual') {
          renderDesignerCanvas();
        }
      });
    } else {
      appState.dirtySlots = true;
      appState.dirtyBench = true;
      appState.dirtySparkline = true;
    }
  }

  function syncLayoutMetaFromServer(payload) {
    if (!payload || typeof payload !== 'object') return;
    let changed = false;
    let revBumped = false;

    if (typeof payload.active_layout_id === 'string' && payload.active_layout_id !== appState.activeLayoutId) {
      appState.activeLayoutId = payload.active_layout_id;
      changed = true;
    }
    if (typeof payload.active_layout_name === 'string' && payload.active_layout_name !== appState.activeLayoutName) {
      appState.activeLayoutName = payload.active_layout_name;
      changed = true;
    }
    if (typeof payload.layout_rev === 'number' && payload.layout_rev !== appState.layoutRev) {
      if (appState.layoutRev > 0 && payload.layout_rev !== appState.layoutRev) {
        revBumped = true;
      }
      appState.layoutRev = payload.layout_rev;
      changed = true;
    }
    if (payload.slot_layout_overrides && typeof payload.slot_layout_overrides === 'object') {
      const nextJson = JSON.stringify(payload.slot_layout_overrides);
      const prevJson = JSON.stringify(appState.slotLayoutOverrides);
      if (nextJson !== prevJson) {
        appState.slotLayoutOverrides = { ...payload.slot_layout_overrides };
        changed = true;
      }
    }

    if (changed) {
      updateActiveLayoutHeader();
      syncSlotLayoutSelects();
    }

    if (revBumped && !designerState.saving) {
      clearTimeout(designerState.externalSyncTimer);
      designerState.externalSyncTimer = setTimeout(() => {
        fetchLayouts({ preserveDraft: true });
      }, 350);
    }
  }

  function updateActiveLayoutHeader() {
    const matched = appState.layouts.find((l) => l.id === appState.activeLayoutId);
    const displayName = matched ? matched.name : (appState.activeLayoutName || appState.activeLayoutId || 'DualShock 4 Classic');
    appState.activeLayoutName = displayName;
    if (els.activeLayoutName) els.activeLayoutName.textContent = displayName;
    if (els.activeLayoutRev) els.activeLayoutRev.textContent = `REV #${appState.layoutRev}`;
  }

  function syncSlotLayoutSelects() {
    const sig = JSON.stringify({
      activeId: appState.activeLayoutId,
      activeName: appState.activeLayoutName,
      overrides: appState.slotLayoutOverrides,
      ids: appState.layouts.map((l) => [l.id, l.name]),
    });
    if (sig === appState.lastSlotLayoutSig) return;
    appState.lastSlotLayoutSig = sig;

    for (let i = 0; i < slotRefs.length; i++) {
      const ref = slotRefs[i];
      if (!ref || !ref.layoutSelect) continue;
      const sel = ref.layoutSelect;
      const overrideId = appState.slotLayoutOverrides[String(i)] || '';
      const targetVal = overrideId || '__global__';

      sel.textContent = '';

      const globalOpt = document.createElement('option');
      globalOpt.value = '__global__';
      globalOpt.textContent = `Global (${appState.activeLayoutName})`;
      sel.appendChild(globalOpt);

      for (const layout of appState.layouts) {
        const opt = document.createElement('option');
        opt.value = layout.id;
        opt.textContent = layout.name;
        sel.appendChild(opt);
      }

      sel.value = Array.from(sel.options).some((o) => o.value === targetVal) ? targetVal : '__global__';
      ref.layoutRow.classList.toggle('is-overridden', Boolean(overrideId));
    }
  }

  async function fetchLayouts(opts = {}) {
    try {
      const resp = await fetch('/api/layouts', { cache: 'no-store' });
      if (!resp.ok) throw new Error(`HTTP ${resp.status}`);
      const data = await resp.json();

      if (Array.isArray(data.layouts)) {
        appState.layouts = data.layouts.map(normalizeLayoutObject);
      }
      if (typeof data.active_id === 'string') {
        appState.activeLayoutId = data.active_id;
      }
      if (typeof data.rev === 'number') {
        appState.layoutRev = data.rev;
      }
      if (data.slot_overrides && typeof data.slot_overrides === 'object') {
        appState.slotLayoutOverrides = { ...data.slot_overrides };
      }

      updateActiveLayoutHeader();
      syncSlotLayoutSelects();
      populateDesignerPresetSelect();

      if (opts.loadId) {
        loadLayoutIntoDesigner(opts.loadId);
      } else if (!designerState.draft && appState.layouts.length > 0) {
        loadLayoutIntoDesigner(appState.activeLayoutId || appState.layouts[0].id);
      } else if (opts.preserveDraft && designerState.draft && !designerState.dirty && !designerState.isNewUnsaved) {
        const refreshed = appState.layouts.find((l) => l.id === designerState.draft.id);
        if (refreshed) {
          loadLayoutIntoDesigner(refreshed.id);
        }
      }
    } catch (_) {
      // Retry lazily if server is starting up
      if (appState.layouts.length === 0) {
        setTimeout(() => fetchLayouts(opts), 3000);
      }
    }
  }

  async function activateSlotLayout(slotIndex, layoutId, selectEl) {
    if (selectEl) selectEl.disabled = true;
    try {
      const resp = await fetch(`/api/layouts/${encodeURIComponent(layoutId)}/activate`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ slot: slotIndex }),
      });
      const data = await resp.json().catch(() => ({}));
      if (!resp.ok || data.ok === false) {
        throw new Error(data.error || data.detail || `HTTP ${resp.status}`);
      }
      if (typeof data.rev === 'number') appState.layoutRev = data.rev;
      if (typeof data.active_id === 'string') appState.activeLayoutId = data.active_id;
      if (data.slot_overrides && typeof data.slot_overrides === 'object') {
        appState.slotLayoutOverrides = { ...data.slot_overrides };
      }
      appState.lastSlotLayoutSig = '';
      updateActiveLayoutHeader();
      syncSlotLayoutSelects();

      const chosen = appState.layouts.find((l) => l.id === layoutId);
      const label = layoutId === '__global__' ? 'GLOBAL' : (chosen ? chosen.name : layoutId);
      showToast(`P${slotIndex + 1} -> ${label} (REV #${appState.layoutRev})`, 'success');
    } catch (err) {
      appState.lastSlotLayoutSig = '';
      syncSlotLayoutSelects();
      showToast(`SLOT P${slotIndex + 1} LAYOUT FAILED: ${err.message}`, 'error');
    } finally {
      if (selectEl) selectEl.disabled = false;
    }
  }

  // ========================================================================
  // LAYOUT DESIGNER RUNTIME
  // ========================================================================

  function wireDesignerControls() {
    // Top bar mode switcher & layout status pill
    els.modeBenchBtn.addEventListener('click', () => setConsoleMode('bench'));
    els.modeDesignerBtn.addEventListener('click', () => setConsoleMode('designer'));
    els.activeLayoutPill.addEventListener('click', () => setConsoleMode('designer'));

    // Preset selector & CRUD toolbar
    els.designerLayoutSelect.addEventListener('change', () => {
      const id = els.designerLayoutSelect.value;
      if (id) loadLayoutIntoDesigner(id);
    });
    els.designerNewBtn.addEventListener('click', createNewLayout);
    els.designerDupBtn.addEventListener('click', duplicateCurrentLayout);
    els.designerDeleteBtn.addEventListener('click', deleteCurrentLayout);
    els.designerImportBtn.addEventListener('click', () => els.designerImportFile.click());
    els.designerImportFile.addEventListener('change', handleYamlFileImport);
    els.designerExportBtn.addEventListener('click', exportCurrentYaml);
    els.designerSaveBtn.addEventListener('click', saveAndPushLayout);
    els.designerErrorClose.addEventListener('click', clearDesignerError);

    // Metadata inputs
    els.designerNameInput.addEventListener('input', () => {
      if (!designerState.draft) return;
      designerState.draft.name = els.designerNameInput.value;
      if (designerState.isNewUnsaved && !designerState.draft.builtin) {
        const autoSlug = slugifyId(designerState.draft.name);
        if (autoSlug) {
          designerState.draft.id = autoSlug;
          els.designerIdInput.value = autoSlug;
        }
      }
      markDesignerDirty();
    });

    els.designerIdInput.addEventListener('input', () => {
      if (!designerState.draft || designerState.draft.builtin) return;
      designerState.draft.id = slugifyId(els.designerIdInput.value);
      markDesignerDirty();
    });
    els.designerIdInput.addEventListener('blur', () => {
      if (!designerState.draft) return;
      if (!designerState.draft.id) {
        designerState.draft.id = makeUniqueLayoutId('custom_layout');
      }
      els.designerIdInput.value = designerState.draft.id;
    });

    // Orientation & IMU switches
    els.orientLandscapeBtn.addEventListener('click', () => setDraftOrientation('landscape'));
    els.orientPortraitBtn.addEventListener('click', () => setDraftOrientation('portrait'));
    els.imuDs4Btn.addEventListener('click', () => setDraftImuProfile('ds4_landscape'));
    els.imuWiiBtn.addEventListener('click', () => setDraftImuProfile('wii_portrait'));

    // Grid Snap toggle
    els.designerGridBtn.addEventListener('click', () => {
      designerState.snapGrid = !designerState.snapGrid;
      els.designerGridBtn.classList.toggle('is-on', designerState.snapGrid);
      els.designerGridBtn.setAttribute('aria-pressed', designerState.snapGrid ? 'true' : 'false');
      els.designerGridBtn.textContent = designerState.snapGrid ? 'GRID 2%' : 'GRID OFF';
      els.phoneSafeArea.classList.toggle('show-grid', designerState.snapGrid);
      els.stageGridCorner.textContent = designerState.snapGrid ? 'SNAP 0.02' : 'SNAP FREE';
    });

    // Visual Canvas vs YAML Code bi-directional toggle
    els.viewVisualBtn.addEventListener('click', () => setDesignerViewMode('visual'));
    els.viewYamlBtn.addEventListener('click', () => setDesignerViewMode('yaml'));

    // Left Palette: primary module add buttons
    document.querySelectorAll('[data-add-module]').forEach((btn) => {
      btn.addEventListener('click', () => {
        addPaletteModule(btn.dataset.addModule);
      });
    });

    // Left Palette: quick stamp DS4 buttons
    document.querySelectorAll('[data-quick-stamp]').forEach((btn) => {
      btn.addEventListener('click', () => {
        addQuickStamp(btn.dataset.quickStamp);
      });
    });

    // Canvas empty-space click deselects
    els.phoneSafeArea.addEventListener('pointerdown', (e) => {
      if (e.target === els.phoneSafeArea || e.target === els.phoneControlsLayer) {
        selectControl(-1);
      }
    });

    // Pointer move / up for smooth direct manipulation
    window.addEventListener('pointermove', handleCanvasPointerMove);
    window.addEventListener('pointerup', handleCanvasPointerUp);
    window.addEventListener('pointercancel', handleCanvasPointerUp);

    // ResizeObserver for exact WYSIWYG parity when frame size changes
    if (typeof ResizeObserver === 'function' && els.phoneSafeArea) {
      const ro = new ResizeObserver(() => {
        if (appState.mode === 'designer' && designerState.viewMode === 'visual' && !designerState.dragState) {
          renderDesignerCanvas();
        }
      });
      ro.observe(els.phoneSafeArea);
    }

    // Inspector live property bindings
    els.inspId.addEventListener('input', () => {
      const ctrl = getSelectedControl();
      if (!ctrl) return;
      ctrl.id = slugifyId(els.inspId.value) || ctrl.id;
      els.inspCtrlIdBadge.textContent = ctrl.id;
      markDesignerDirty();
      renderDesignerLayers();
    });

    els.inspBinding.addEventListener('change', () => {
      const ctrl = getSelectedControl();
      if (!ctrl) return;
      ctrl.binding = els.inspBinding.value;
      markDesignerDirty();
      renderDesignerLayers();
      renderDesignerCanvas();
    });

    els.inspType.addEventListener('change', () => {
      const ctrl = getSelectedControl();
      if (!ctrl) return;
      ctrl.type = els.inspType.value;
      if (ctrl.type === 'dpad') {
        ctrl.shape = 'cross';
      } else if (ctrl.type === 'stick') {
        ctrl.shape = 'circle';
      } else if (ctrl.type === 'trigger' || ctrl.type === 'touchpad') {
        ctrl.shape = 'rect';
      }
      markDesignerDirty();
      renderDesignerInspector();
      renderDesignerLayers();
      renderDesignerCanvas();
    });

    els.inspLabel.addEventListener('input', () => {
      const ctrl = getSelectedControl();
      if (!ctrl) return;
      ctrl.label = els.inspLabel.value;
      markDesignerDirty();
      renderDesignerLayers();
      renderDesignerCanvas();
    });

    els.inspGlyph.addEventListener('change', () => {
      const ctrl = getSelectedControl();
      if (!ctrl) return;
      ctrl.glyph = els.inspGlyph.value;
      markDesignerDirty();
      renderDesignerCanvas();
    });

    els.inspShape.addEventListener('change', () => {
      const ctrl = getSelectedControl();
      if (!ctrl) return;
      ctrl.shape = els.inspShape.value;
      markDesignerDirty();
      renderDesignerInspector();
      renderDesignerCanvas();
    });

    els.inspAccentSwatches.querySelectorAll('[data-accent]').forEach((btn) => {
      btn.addEventListener('click', () => {
        const ctrl = getSelectedControl();
        if (!ctrl) return;
        ctrl.accent = btn.dataset.accent;
        markDesignerDirty();
        renderDesignerInspector();
        renderDesignerLayers();
        renderDesignerCanvas();
      });
    });

    const setTriggerFlag = (prop, value) => {
      const ctrl = getSelectedControl();
      if (!ctrl) return;
      ctrl[prop] = Boolean(value);
      markDesignerDirty();
      renderDesignerInspector();
      renderDesignerCanvas();
    };
    els.inspAxisNormal.addEventListener('click', () => setTriggerFlag('invert_axis', false));
    els.inspAxisInvert.addEventListener('click', () => setTriggerFlag('invert_axis', true));
    els.inspFillDown.addEventListener('click', () => setTriggerFlag('invert_fill', false));
    els.inspFillUp.addEventListener('click', () => setTriggerFlag('invert_fill', true));

    const wireSlider = (inputEl, valEl, prop, min, max) => {
      inputEl.addEventListener('input', () => {
        const ctrl = getSelectedControl();
        if (!ctrl) return;
        const v = roundCoord(clamp(parseFloat(inputEl.value) || 0, min, max));
        ctrl[prop] = v;
        if (prop === 'size' && isSquareControl(ctrl)) {
          ctrl.height = v;
        }
        valEl.textContent = v.toFixed(2);
        markDesignerDirty();
        renderDesignerCanvas();
        updateStageCoordReadout();
      });
    };

    wireSlider(els.inspX, els.inspXVal, 'x', 0.02, 0.98);
    wireSlider(els.inspY, els.inspYVal, 'y', 0.02, 0.98);
    wireSlider(els.inspSize, els.inspSizeVal, 'size', 0.04, 0.85);
    wireSlider(els.inspHeight, els.inspHeightVal, 'height', 0.04, 0.85);

    els.inspDupBtn.addEventListener('click', duplicateSelectedControl);
    els.inspRemoveBtn.addEventListener('click', removeSelectedControl);

    // YAML Code Editor events
    els.designerYamlEditor.addEventListener('input', () => {
      designerState.yamlDirty = true;
      markDesignerDirty();
      updateYamlStats();
    });
    els.designerYamlEditor.addEventListener('keydown', (e) => {
      if (e.key === 'Tab') {
        e.preventDefault();
        const ta = els.designerYamlEditor;
        const start = ta.selectionStart;
        const end = ta.selectionEnd;
        ta.value = `${ta.value.slice(0, start)}  ${ta.value.slice(end)}`;
        ta.selectionStart = ta.selectionEnd = start + 2;
        designerState.yamlDirty = true;
        markDesignerDirty();
      }
    });

    els.yamlApplyBtn.addEventListener('click', () => {
      if (applyYamlEditorToDraft()) {
        setDesignerViewMode('visual');
        showToast('YAML SYNCED TO VISUAL CANVAS', 'success');
      }
    });
    els.yamlCopyBtn.addEventListener('click', () => {
      copyTextWithFeedback(els.designerYamlEditor.value, els.yamlCopyBtn, 'COPY YAML');
    });

    // Keyboard nudging / delete / duplicate on Visual Canvas
    window.addEventListener('keydown', handleDesignerKeydown);
  }

  function populateDesignerPresetSelect() {
    const sel = els.designerLayoutSelect;
    if (!sel) return;
    sel.textContent = '';

    for (const layout of appState.layouts) {
      const opt = document.createElement('option');
      opt.value = layout.id;
      const suffix = layout.builtin ? ' [BUILT-IN]' : ' [CUSTOM]';
      const activeMark = layout.id === appState.activeLayoutId ? '★ ' : '';
      opt.textContent = `${activeMark}${layout.name}${suffix}`;
      sel.appendChild(opt);
    }

    if (designerState.isNewUnsaved && designerState.draft) {
      const draftOpt = document.createElement('option');
      draftOpt.value = '__unsaved__';
      draftOpt.textContent = `● ${designerState.draft.name || 'Untitled Layout'} [UNSAVED]`;
      sel.appendChild(draftOpt);
      sel.value = '__unsaved__';
    } else if (designerState.loadedId && Array.from(sel.options).some((o) => o.value === designerState.loadedId)) {
      sel.value = designerState.loadedId;
    }
  }

  function loadLayoutIntoDesigner(layoutId) {
    const found = appState.layouts.find((l) => l.id === layoutId) || appState.layouts[0];
    if (!found) return;

    clearDesignerError();
    designerState.loadedId = found.id;
    designerState.draft = deepCloneLayout(found);
    designerState.isNewUnsaved = false;
    designerState.dirty = false;
    designerState.yamlDirty = false;
    designerState.selectedCtrlIndex = designerState.draft.controls.length > 0 ? 0 : -1;

    syncDesignerToolbarFromDraft();
    els.designerYamlEditor.value = found.yaml && found.yaml.trim()
      ? found.yaml
      : layoutToYaml(designerState.draft);
    updateYamlStats();

    renderDesignerAll();
  }

  function createNewLayout() {
    clearDesignerError();
    const id = makeUniqueLayoutId('custom_layout');
    designerState.loadedId = null;
    designerState.isNewUnsaved = true;
    designerState.dirty = true;
    designerState.yamlDirty = false;
    designerState.draft = {
      id,
      name: 'Custom Layout',
      orientation: 'landscape',
      imu_profile: 'ds4_landscape',
      description: 'Custom tactile controller layout',
      builtin: false,
      controls: [],
    };
    designerState.selectedCtrlIndex = -1;

    syncDesignerToolbarFromDraft();
    els.designerYamlEditor.value = layoutToYaml(designerState.draft);
    updateYamlStats();
    setDesignerViewMode('visual', true);
    renderDesignerAll();
    els.designerNameInput.focus();
    els.designerNameInput.select();
    showToast('NEW BLANK LAYOUT READY', 'info');
  }

  function duplicateCurrentLayout() {
    if (!designerState.draft) return;
    if (designerState.viewMode === 'yaml' && designerState.yamlDirty) {
      if (!applyYamlEditorToDraft()) return;
    }

    clearDesignerError();
    const copy = deepCloneLayout(designerState.draft);
    copy.id = makeUniqueLayoutId(`${copy.id || 'layout'}_copy`);
    copy.name = `${copy.name || 'Layout'} Copy`;
    copy.builtin = false;

    designerState.loadedId = null;
    designerState.isNewUnsaved = true;
    designerState.dirty = true;
    designerState.yamlDirty = false;
    designerState.draft = copy;
    designerState.selectedCtrlIndex = copy.controls.length > 0 ? 0 : -1;

    syncDesignerToolbarFromDraft();
    els.designerYamlEditor.value = layoutToYaml(copy);
    updateYamlStats();
    renderDesignerAll();
    showToast(`DUPLICATED AS "${copy.name}"`, 'info');
  }

  async function deleteCurrentLayout() {
    if (!designerState.draft || designerState.draft.builtin || designerState.isNewUnsaved) return;
    const targetId = designerState.draft.id;
    const targetName = designerState.draft.name || targetId;
    if (!window.confirm(`Delete custom layout "${targetName}" (${targetId}.yaml)?`)) return;

    els.designerDeleteBtn.disabled = true;
    try {
      const resp = await fetch(`/api/layouts/${encodeURIComponent(targetId)}`, { method: 'DELETE' });
      const data = await resp.json().catch(() => ({}));
      if (!resp.ok || data.ok === false) {
        throw new Error(data.error || data.detail || `HTTP ${resp.status}`);
      }
      showToast(`DELETED "${targetName}"`, 'success');
      designerState.draft = null;
      await fetchLayouts({ loadId: data.active_id || undefined });
    } catch (err) {
      showDesignerError(`Delete failed: ${err.message}`);
    } finally {
      syncDesignerToolbarFromDraft();
    }
  }

  async function handleYamlFileImport(e) {
    const file = e.target.files && e.target.files[0];
    e.target.value = '';
    if (!file) return;

    try {
      const text = await file.text();
      const parsed = parseLayoutYaml(text);
      parsed.builtin = false;
      if (!parsed.id) {
        const stem = file.name.replace(/\.(ya?ml)$/i, '');
        parsed.id = slugifyId(stem) || makeUniqueLayoutId('imported_layout');
      }
      clearDesignerError();
      designerState.draft = parsed;
      designerState.loadedId = null;
      designerState.isNewUnsaved = true;
      designerState.dirty = true;
      designerState.yamlDirty = false;
      designerState.selectedCtrlIndex = parsed.controls.length > 0 ? 0 : -1;

      els.designerYamlEditor.value = text;
      updateYamlStats();
      syncDesignerToolbarFromDraft();
      renderDesignerAll();
      showToast(`IMPORTED ${file.name} — CLICK SAVE & PUSH`, 'success');
    } catch (err) {
      showDesignerError(`Import YAML error: ${err.message}`);
    }
  }

  function exportCurrentYaml() {
    if (!designerState.draft) return;
    const yamlText = designerState.viewMode === 'yaml'
      ? els.designerYamlEditor.value
      : layoutToYaml(designerState.draft);

    const filename = `${slugifyId(designerState.draft.id) || 'phonepad_layout'}.yaml`;
    const blob = new Blob([yamlText], { type: 'text/yaml;charset=utf-8' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = filename;
    document.body.appendChild(a);
    a.click();
    document.body.removeChild(a);
    setTimeout(() => URL.revokeObjectURL(url), 1000);
    showToast(`EXPORTED ${filename}`, 'info');
  }

  async function saveAndPushLayout() {
    if (!designerState.draft || designerState.saving) return;
    clearDesignerError();

    let payload;
    if (designerState.viewMode === 'yaml') {
      const rawYaml = els.designerYamlEditor.value;
      if (!rawYaml.trim()) {
        showDesignerError('YAML source cannot be empty.');
        return;
      }
      payload = { yaml: rawYaml, activate: true, slot: null };
    } else {
      const cleanId = slugifyId(designerState.draft.id || els.designerIdInput.value);
      if (!cleanId) {
        showDesignerError('Layout ID must contain at least one letter or digit.');
        return;
      }
      designerState.draft.id = cleanId;
      els.designerIdInput.value = cleanId;
      payload = {
        layout: buildLayoutPayload(designerState.draft),
        activate: true,
        slot: null,
      };
    }

    designerState.saving = true;
    const origBtnHtml = els.designerSaveBtn.innerHTML;
    els.designerSaveBtn.disabled = true;
    els.designerSaveBtn.textContent = 'PUSHING…';

    try {
      const resp = await fetch('/api/layouts', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(payload),
      });
      const data = await resp.json().catch(() => ({}));
      if (!resp.ok || data.ok === false) {
        throw new Error(data.error || data.detail || `Server rejected layout (HTTP ${resp.status})`);
      }

      const savedLayout = data.layout ? normalizeLayoutObject(data.layout) : deepCloneLayout(designerState.draft);
      const rev = typeof data.rev === 'number' ? data.rev : appState.layoutRev + 1;
      appState.layoutRev = rev;
      appState.activeLayoutId = savedLayout.id;
      appState.activeLayoutName = savedLayout.name;

      designerState.loadedId = savedLayout.id;
      designerState.draft = deepCloneLayout(savedLayout);
      designerState.isNewUnsaved = false;
      designerState.dirty = false;
      designerState.yamlDirty = false;
      if (designerState.selectedCtrlIndex >= savedLayout.controls.length) {
        designerState.selectedCtrlIndex = savedLayout.controls.length - 1;
      }

      if (typeof data.yaml === 'string') {
        els.designerYamlEditor.value = data.yaml;
      } else {
        els.designerYamlEditor.value = layoutToYaml(savedLayout);
      }
      updateYamlStats();

      // Refresh complete layout catalog so dropdowns & rack reflect saved layout
      await fetchLayouts({ loadId: savedLayout.id });
      showToast(`PUSHED REV #${rev} TO PHONES`, 'success');
    } catch (err) {
      showDesignerError(err.message || 'Failed to save layout');
      showToast('SAVE FAILED — CHECK VALIDATION ERROR', 'error');
    } finally {
      designerState.saving = false;
      els.designerSaveBtn.disabled = false;
      els.designerSaveBtn.innerHTML = origBtnHtml;
    }
  }

  function setDraftOrientation(orientation) {
    if (!designerState.draft) return;
    designerState.draft.orientation = orientation === 'portrait' ? 'portrait' : 'landscape';
    markDesignerDirty();
    syncDesignerToolbarFromDraft();
    renderDesignerCanvas();
  }

  function setDraftImuProfile(profile) {
    if (!designerState.draft) return;
    designerState.draft.imu_profile = profile === 'wii_portrait' ? 'wii_portrait' : 'ds4_landscape';
    markDesignerDirty();
    syncDesignerToolbarFromDraft();
    els.stageImuReadout.textContent = `IMU: ${designerState.draft.imu_profile.toUpperCase()}`;
  }

  function setDesignerViewMode(viewMode, force = false) {
    const toYaml = viewMode === 'yaml';
    if (!force && designerState.viewMode === viewMode) return;

    if (toYaml) {
      clearDesignerError();
      if (designerState.draft && (!designerState.yamlDirty || force)) {
        els.designerYamlEditor.value = layoutToYaml(designerState.draft);
        designerState.yamlDirty = false;
      }
      updateYamlStats();
    } else if (!force && designerState.yamlDirty) {
      if (!applyYamlEditorToDraft()) {
        return; // Keep user in YAML mode so they can fix syntax error
      }
    }

    designerState.viewMode = toYaml ? 'yaml' : 'visual';
    els.viewVisualBtn.classList.toggle('active', !toYaml);
    els.viewVisualBtn.setAttribute('aria-selected', !toYaml ? 'true' : 'false');
    els.viewYamlBtn.classList.toggle('active', toYaml);
    els.viewYamlBtn.setAttribute('aria-selected', toYaml ? 'true' : 'false');

    els.designerVisualWorkspace.hidden = toYaml;
    els.designerYamlWorkspace.hidden = !toYaml;

    if (!toYaml) {
      requestAnimationFrame(() => renderDesignerAll());
    }
  }

  function applyYamlEditorToDraft() {
    try {
      const parsed = parseLayoutYaml(els.designerYamlEditor.value);
      const prevBuiltin = designerState.draft ? Boolean(designerState.draft.builtin && parsed.id === designerState.draft.id) : false;
      parsed.builtin = prevBuiltin;
      designerState.draft = parsed;
      designerState.yamlDirty = false;
      if (designerState.selectedCtrlIndex >= parsed.controls.length) {
        designerState.selectedCtrlIndex = parsed.controls.length - 1;
      }
      clearDesignerError();
      syncDesignerToolbarFromDraft();
      renderDesignerAll();
      return true;
    } catch (err) {
      showDesignerError(`YAML Parse Error: ${err.message}`);
      return false;
    }
  }

  function syncDesignerToolbarFromDraft() {
    const d = designerState.draft;
    if (!d) return;

    populateDesignerPresetSelect();

    els.designerNameInput.value = d.name || '';
    els.designerIdInput.value = d.id || '';
    els.designerIdInput.readOnly = Boolean(d.builtin);

    const badge = els.designerBuiltinBadge;
    badge.className = 'layout-kind-badge mono-val';
    if (designerState.dirty || designerState.isNewUnsaved) {
      badge.textContent = designerState.isNewUnsaved ? 'UNSAVED' : 'MODIFIED';
      badge.classList.add('is-dirty');
    } else if (d.builtin) {
      badge.textContent = 'BUILT-IN';
    } else {
      badge.textContent = 'CUSTOM';
      badge.classList.add('is-custom');
    }

    els.designerDeleteBtn.disabled = Boolean(d.builtin || designerState.isNewUnsaved);

    const isPortrait = d.orientation === 'portrait';
    els.orientLandscapeBtn.classList.toggle('active', !isPortrait);
    els.orientLandscapeBtn.setAttribute('aria-pressed', !isPortrait ? 'true' : 'false');
    els.orientPortraitBtn.classList.toggle('active', isPortrait);
    els.orientPortraitBtn.setAttribute('aria-pressed', isPortrait ? 'true' : 'false');

    const isWii = d.imu_profile === 'wii_portrait';
    els.imuDs4Btn.classList.toggle('active', !isWii);
    els.imuDs4Btn.setAttribute('aria-pressed', !isWii ? 'true' : 'false');
    els.imuWiiBtn.classList.toggle('active', isWii);
    els.imuWiiBtn.setAttribute('aria-pressed', isWii ? 'true' : 'false');

    els.stageOrientLabel.textContent = isPortrait ? '9:19.5 PORTRAIT' : '19.5:9 LANDSCAPE';
    els.stageImuReadout.textContent = `IMU: ${(d.imu_profile || 'ds4_landscape').toUpperCase()}`;
  }

  function markDesignerDirty() {
    designerState.dirty = true;
    if (designerState.viewMode === 'visual' && designerState.draft) {
      els.designerYamlEditor.value = layoutToYaml(designerState.draft);
      designerState.yamlDirty = false;
      updateYamlStats();
    }
    syncDesignerToolbarFromDraft();
  }

  function updateYamlStats() {
    const val = els.designerYamlEditor.value || '';
    const lines = val ? val.split('\n').length : 0;
    els.yamlStatsReadout.textContent = `${lines} LINES`;
  }

  function showDesignerError(message) {
    els.designerErrorText.textContent = message;
    els.designerErrorBanner.hidden = false;
  }

  function clearDesignerError() {
    els.designerErrorBanner.hidden = true;
    els.designerErrorText.textContent = '';
  }

  // ========================================================================
  // PALETTE MODULE INSERTION & CONTROL CRUD
  // ========================================================================

  function addPaletteModule(kind) {
    if (!designerState.draft) return;
    const ctrls = designerState.draft.controls;
    const usedBindings = new Set(ctrls.map((c) => c.binding));
    let spec;

    if (kind === 'button') {
      const btnOrder = ['cross', 'circle', 'square', 'triangle', 'l1', 'r1', 'share', 'options', 'ps', 'l3', 'r3', 'touchpad_click', 'l2', 'r2'];
      const nextBinding = btnOrder.find((b) => !usedBindings.has(b)) || 'cross';
      spec = { ...QUICK_STAMP_TEMPLATES[nextBinding] };
    } else if (kind === 'stick') {
      const binding = !usedBindings.has('left_stick') ? 'left_stick' : 'right_stick';
      spec = {
        type: 'stick',
        binding,
        label: binding === 'left_stick' ? 'L-STK' : 'R-STK',
        glyph: 'none',
        shape: 'circle',
        size: 0.24,
        height: 0.24,
        accent: 'vermilion',
      };
    } else if (kind === 'dpad') {
      spec = {
        type: 'dpad',
        binding: 'dpad',
        label: 'D-PAD',
        glyph: 'none',
        shape: 'cross',
        size: 0.24,
        height: 0.24,
        accent: 'default',
      };
    } else if (kind === 'trigger') {
      const binding = !usedBindings.has('l2') ? 'l2' : 'r2';
      spec = {
        type: 'trigger',
        binding,
        label: binding.toUpperCase(),
        glyph: 'none',
        shape: 'rect',
        size: 0.12,
        height: 0.16,
        accent: 'vermilion',
      };
    } else if (kind === 'touchpad') {
      spec = {
        type: 'touchpad',
        binding: 'touchpad',
        label: 'TOUCHPAD',
        glyph: 'none',
        shape: 'rect',
        size: 0.28,
        height: 0.22,
        accent: 'mint',
      };
    } else {
      return;
    }

    insertNewControl(spec);
  }

  function addQuickStamp(bindingKey) {
    if (!designerState.draft) return;
    const tpl = QUICK_STAMP_TEMPLATES[bindingKey];
    if (!tpl) return;
    insertNewControl({ ...tpl });
  }

  function insertNewControl(spec) {
    const ctrls = designerState.draft.controls;
    // Slight cascade offset if something already sits at exact center
    let x = 0.50;
    let y = 0.50;
    for (let attempt = 0; attempt < 10; attempt++) {
      const collides = ctrls.some((c) => Math.abs(c.x - x) < 0.025 && Math.abs(c.y - y) < 0.025);
      if (!collides) break;
      x = clamp(roundCoord(x + 0.04), 0.1, 0.9);
      y = clamp(roundCoord(y + 0.04), 0.1, 0.9);
    }

    const ctrl = normalizeControl({
      ...spec,
      id: makeUniqueControlId(spec.binding || spec.type || 'ctrl'),
      x: maybeSnap(x),
      y: maybeSnap(y),
    });

    ctrls.push(ctrl);
    designerState.selectedCtrlIndex = ctrls.length - 1;
    markDesignerDirty();
    renderDesignerAll();
  }

  function duplicateSelectedControl() {
    const ctrl = getSelectedControl();
    if (!ctrl || !designerState.draft) return;

    const copy = normalizeControl({
      ...ctrl,
      id: makeUniqueControlId(ctrl.id || ctrl.binding),
      x: maybeSnap(clamp(ctrl.x + 0.04, 0.04, 0.96)),
      y: maybeSnap(clamp(ctrl.y + 0.04, 0.04, 0.96)),
    });
    designerState.draft.controls.push(copy);
    designerState.selectedCtrlIndex = designerState.draft.controls.length - 1;
    markDesignerDirty();
    renderDesignerAll();
  }

  function removeSelectedControl() {
    if (!designerState.draft || designerState.selectedCtrlIndex < 0) return;
    designerState.draft.controls.splice(designerState.selectedCtrlIndex, 1);
    if (designerState.selectedCtrlIndex >= designerState.draft.controls.length) {
      designerState.selectedCtrlIndex = designerState.draft.controls.length - 1;
    }
    markDesignerDirty();
    renderDesignerAll();
  }

  function selectControl(index) {
    if (!designerState.draft) return;
    const validIdx = index >= 0 && index < designerState.draft.controls.length ? index : -1;
    designerState.selectedCtrlIndex = validIdx;
    renderDesignerLayers();
    renderDesignerInspector();
    renderDesignerCanvas();
  }

  function getSelectedControl() {
    if (!designerState.draft) return null;
    const idx = designerState.selectedCtrlIndex;
    if (idx < 0 || idx >= designerState.draft.controls.length) return null;
    return designerState.draft.controls[idx];
  }

  // ========================================================================
  // VISUAL CANVAS RENDERER (TRUE WYSIWYG ANDROID PARITY)
  // ========================================================================

  function renderDesignerAll() {
    renderDesignerLayers();
    renderDesignerInspector();
    renderDesignerCanvas();
  }

  function renderDesignerLayers() {
    const list = els.designerLayersList;
    if (!list || !designerState.draft) return;
    const ctrls = designerState.draft.controls;

    els.designerLayersCount.textContent = `${ctrls.length} CTRL`;
    list.textContent = '';

    if (ctrls.length === 0) {
      const empty = document.createElement('div');
      empty.className = 'layers-empty';
      empty.textContent = 'NO CONTROLS YET';
      list.appendChild(empty);
      return;
    }

    ctrls.forEach((ctrl, idx) => {
      const item = document.createElement('div');
      item.className = 'layer-item' + (idx === designerState.selectedCtrlIndex ? ' is-selected' : '');
      item.setAttribute('role', 'option');
      item.setAttribute('aria-selected', idx === designerState.selectedCtrlIndex ? 'true' : 'false');

      const left = document.createElement('div');
      left.className = 'layer-left';

      const dot = document.createElement('span');
      dot.className = 'layer-dot';
      dot.style.backgroundColor = ACCENT_HEX[ctrl.accent] || ACCENT_HEX.default;

      const typeTag = document.createElement('span');
      typeTag.className = 'layer-type-tag';
      typeTag.textContent = TYPE_SHORT[ctrl.type] || 'CTL';

      const name = document.createElement('span');
      name.className = 'layer-name';
      name.textContent = ctrl.label || ctrl.id;

      left.appendChild(dot);
      left.appendChild(typeTag);
      left.appendChild(name);

      const bind = document.createElement('span');
      bind.className = 'layer-binding';
      bind.textContent = ctrl.binding;

      item.appendChild(left);
      item.appendChild(bind);

      item.addEventListener('click', () => selectControl(idx));
      list.appendChild(item);
    });
  }

  function renderDesignerInspector() {
    const ctrl = getSelectedControl();
    if (!ctrl) {
      els.inspCtrlIdBadge.textContent = 'NONE';
      els.inspectorEmpty.hidden = false;
      els.inspectorForm.hidden = true;
      updateStageCoordReadout();
      return;
    }

    els.inspectorEmpty.hidden = true;
    els.inspectorForm.hidden = false;
    els.inspCtrlIdBadge.textContent = ctrl.id || 'CTRL';

    els.inspId.value = ctrl.id || '';
    els.inspBinding.value = VALID_BINDINGS.includes(ctrl.binding) ? ctrl.binding : 'cross';
    els.inspType.value = VALID_TYPES.includes(ctrl.type) ? ctrl.type : 'button';
    els.inspLabel.value = ctrl.label || '';
    els.inspGlyph.value = VALID_GLYPHS.includes(ctrl.glyph) ? ctrl.glyph : 'none';
    els.inspShape.value = VALID_SHAPES.includes(ctrl.shape) ? ctrl.shape : 'circle';

    els.inspAccentSwatches.querySelectorAll('[data-accent]').forEach((btn) => {
      btn.classList.toggle('is-active', btn.dataset.accent === (ctrl.accent || 'default'));
    });

    const isSq = isSquareControl(ctrl);
    els.inspSizeLabel.textContent = isSq ? 'SIZE (MIN DIM)' : 'WIDTH';
    els.inspHeightGroup.hidden = isSq;

    els.inspX.value = ctrl.x.toFixed(2);
    els.inspXVal.textContent = ctrl.x.toFixed(2);
    els.inspY.value = ctrl.y.toFixed(2);
    els.inspYVal.textContent = ctrl.y.toFixed(2);
    els.inspSize.value = ctrl.size.toFixed(2);
    els.inspSizeVal.textContent = ctrl.size.toFixed(2);
    els.inspHeight.value = ctrl.height.toFixed(2);
    els.inspHeightVal.textContent = ctrl.height.toFixed(2);

    const isTrigger = ctrl.type === 'trigger';
    els.inspTriggerGroup.hidden = !isTrigger;
    if (isTrigger) {
      const invAxis = Boolean(ctrl.invert_axis);
      const invFill = Boolean(ctrl.invert_fill);
      els.inspAxisNormal.classList.toggle('active', !invAxis);
      els.inspAxisInvert.classList.toggle('active', invAxis);
      els.inspFillDown.classList.toggle('active', !invFill);
      els.inspFillUp.classList.toggle('active', invFill);
    }

    updateStageCoordReadout();
  }

  function updateStageCoordReadout() {
    const ctrl = getSelectedControl();
    if (!ctrl) {
      els.stageCoordReadout.textContent = 'SELECT A CONTROL';
      return;
    }
    if (isSquareControl(ctrl)) {
      els.stageCoordReadout.textContent = `X ${ctrl.x.toFixed(2)} · Y ${ctrl.y.toFixed(2)} · S ${ctrl.size.toFixed(2)}`;
    } else {
      els.stageCoordReadout.textContent = `X ${ctrl.x.toFixed(2)} · Y ${ctrl.y.toFixed(2)} · W ${ctrl.size.toFixed(2)} · H ${ctrl.height.toFixed(2)}`;
    }
  }

  function renderDesignerCanvas() {
    const d = designerState.draft;
    if (!d || !els.phoneFrame || !els.phoneSafeArea || !els.phoneControlsLayer) return;

    const isPortrait = d.orientation === 'portrait';
    els.phoneFrame.classList.toggle('orient-portrait', isPortrait);
    els.phoneFrame.classList.toggle('orient-landscape', !isPortrait);
    els.phoneSafeArea.classList.toggle('show-grid', designerState.snapGrid);

    const ctrls = d.controls || [];
    els.phoneEmptyHint.hidden = ctrls.length > 0;
    els.stageCountReadout.textContent = `${ctrls.length} ${ctrls.length === 1 ? 'CONTROL' : 'CONTROLS'}`;

    const W = els.phoneSafeArea.clientWidth || (isPortrait ? 256 : 720);
    const H = els.phoneSafeArea.clientHeight || (isPortrait ? 550 : 332);
    const minWH = Math.min(W, H);

    els.phoneControlsLayer.textContent = '';

    ctrls.forEach((ctrl, idx) => {
      const el = document.createElement('div');
      const isSelected = idx === designerState.selectedCtrlIndex;
      el.className = [
        'canvas-ctrl',
        `ctrl-type-${ctrl.type}`,
        `ctrl-shape-${ctrl.shape}`,
        `accent-${ctrl.accent || 'default'}`,
        isSelected ? 'is-selected' : '',
      ].filter(Boolean).join(' ');
      el.dataset.ctrlIndex = String(idx);

      applyControlBoxGeometry(el, ctrl, W, H, minWH);

      // Inner WYSIWYG Hardware Body
      const body = document.createElement('div');
      body.className = 'ctrl-body';
      populateControlVisualBody(body, ctrl);
      el.appendChild(body);

      // Selection Reticle + Live Coordinate Chip
      const reticle = document.createElement('div');
      reticle.className = 'ctrl-selection-reticle';
      const coordChip = document.createElement('span');
      coordChip.className = 'ctrl-coord-chip';
      coordChip.textContent = `${ctrl.x.toFixed(2)}, ${ctrl.y.toFixed(2)}`;
      reticle.appendChild(coordChip);
      el.appendChild(reticle);

      // Bottom-Right Resize Handle
      const handle = document.createElement('div');
      handle.className = 'ctrl-resize-handle';
      handle.title = 'Drag to resize control';
      handle.addEventListener('pointerdown', (e) => {
        e.stopPropagation();
        startCanvasDrag(e, idx, 'resize');
      });
      el.appendChild(handle);

      el.addEventListener('pointerdown', (e) => {
        e.stopPropagation();
        startCanvasDrag(e, idx, 'move');
      });

      els.phoneControlsLayer.appendChild(el);
    });
  }

  function applyControlBoxGeometry(el, ctrl, W, H, minWH) {
    let pxW;
    let pxH;
    if (isSquareControl(ctrl)) {
      pxW = Math.max(22, ctrl.size * minWH);
      pxH = pxW;
    } else {
      pxW = Math.max(26, ctrl.size * W);
      pxH = Math.max(20, ctrl.height * H);
    }

    el.style.left = `${(ctrl.x * 100).toFixed(3)}%`;
    el.style.top = `${(ctrl.y * 100).toFixed(3)}%`;
    el.style.width = `${pxW.toFixed(1)}px`;
    el.style.height = `${pxH.toFixed(1)}px`;
  }

  function populateControlVisualBody(body, ctrl) {
    if (ctrl.type === 'stick') {
      const ring = document.createElement('div');
      ring.className = 'stick-cal-ring';
      const puck = document.createElement('div');
      puck.className = 'stick-knurl-puck';
      const tag = document.createElement('span');
      tag.className = 'stick-micro-tag';
      tag.textContent = ctrl.label || (ctrl.binding === 'right_stick' ? 'R' : 'L');
      body.appendChild(ring);
      body.appendChild(puck);
      body.appendChild(tag);
      return;
    }

    if (ctrl.type === 'dpad') {
      const strokeColor = ctrl.accent && ctrl.accent !== 'default' ? ACCENT_HEX[ctrl.accent] : '#6E7788';
      body.innerHTML = `
        <svg class="dpad-svg-art" viewBox="0 0 100 100" aria-hidden="true">
          <path d="M 38 10 H 62 V 38 H 90 V 62 H 62 V 90 H 38 V 62 H 10 V 38 H 38 Z"
                fill="#1D2028" stroke="${strokeColor}" stroke-width="3" stroke-linejoin="round" />
          <polygon points="50,18 56,28 44,28" fill="#8C95A6" />
          <polygon points="50,82 56,72 44,72" fill="#8C95A6" />
          <polygon points="18,50 28,44 28,56" fill="#8C95A6" />
          <polygon points="82,50 72,44 72,56" fill="#8C95A6" />
          <circle cx="50" cy="50" r="6" fill="#0E1014" stroke="#363C47" stroke-width="2" />
        </svg>
      `;
      return;
    }

    if (ctrl.type === 'trigger') {
      const invAxis = Boolean(ctrl.invert_axis);
      const invFill = Boolean(ctrl.invert_fill);
      const bar = document.createElement('div');
      bar.className = 'trigger-bar-preview ' + (invFill ? 'fill-from-bottom' : 'fill-from-top');
      const lbl = document.createElement('span');
      lbl.className = 'trigger-label-overlay';
      const title = document.createElement('span');
      title.textContent = ctrl.label || ctrl.binding.toUpperCase();
      const dir = document.createElement('span');
      dir.className = 'trigger-dir-tag';
      dir.textContent = invAxis ? 'PUSH ↑' : 'PULL ↓';
      lbl.appendChild(title);
      lbl.appendChild(dir);
      body.appendChild(bar);
      body.appendChild(lbl);
      return;
    }

    if (ctrl.type === 'touchpad') {
      const ch = document.createElement('div');
      ch.className = 'tp-cross-h';
      const cv = document.createElement('div');
      cv.className = 'tp-cross-v';
      const lbl = document.createElement('span');
      lbl.className = 'tp-label-overlay';
      lbl.textContent = ctrl.label || 'TOUCHPAD';
      body.appendChild(ch);
      body.appendChild(cv);
      body.appendChild(lbl);
      return;
    }

    // Standard Button (with optional PlayStation SVG Glyph)
    if (ctrl.glyph && ctrl.glyph !== 'none') {
      const stroke = ctrl.accent && ctrl.accent !== 'default'
        ? ACCENT_HEX[ctrl.accent]
        : (GLYPH_DEFAULT_COLOR[ctrl.glyph] || '#EAECEF');
      body.innerHTML = buildGlyphSvgMarkup(ctrl.glyph, stroke);
      return;
    }

    const lbl = document.createElement('span');
    lbl.className = 'ctrl-text-label';
    lbl.textContent = ctrl.label || ctrl.binding.toUpperCase();
    body.appendChild(lbl);
  }

  function buildGlyphSvgMarkup(glyph, stroke) {
    if (glyph === 'triangle') {
      return `<svg class="ctrl-glyph-svg" viewBox="0 0 32 32" aria-hidden="true"><polygon points="16,5 28,25 4,25" fill="none" stroke="${stroke}" stroke-width="2.6" stroke-linejoin="round"/></svg>`;
    }
    if (glyph === 'circle') {
      return `<svg class="ctrl-glyph-svg" viewBox="0 0 32 32" aria-hidden="true"><circle cx="16" cy="16" r="10.5" fill="none" stroke="${stroke}" stroke-width="2.6"/></svg>`;
    }
    if (glyph === 'cross') {
      return `<svg class="ctrl-glyph-svg" viewBox="0 0 32 32" aria-hidden="true"><line x1="7" y1="7" x2="25" y2="25" stroke="${stroke}" stroke-width="2.8" stroke-linecap="round"/><line x1="25" y1="7" x2="7" y2="25" stroke="${stroke}" stroke-width="2.8" stroke-linecap="round"/></svg>`;
    }
    if (glyph === 'square') {
      return `<svg class="ctrl-glyph-svg" viewBox="0 0 32 32" aria-hidden="true"><rect x="6.5" y="6.5" width="19" height="19" rx="2" fill="none" stroke="${stroke}" stroke-width="2.6"/></svg>`;
    }
    if (glyph === 'home') {
      return `<svg class="ctrl-glyph-svg" viewBox="0 0 32 32" aria-hidden="true"><path d="M5 16L16 6L27 16V26H19V19H13V26H5Z" fill="none" stroke="${stroke}" stroke-width="2.3" stroke-linejoin="round"/></svg>`;
    }
    return '';
  }

  // ========================================================================
  // POINTER-EVENT DIRECT MANIPULATION (DRAG & RESIZE)
  // ========================================================================

  function startCanvasDrag(e, ctrlIndex, kind) {
    if (!designerState.draft) return;
    const ctrl = designerState.draft.controls[ctrlIndex];
    if (!ctrl) return;

    const alreadySelected = designerState.selectedCtrlIndex === ctrlIndex;
    designerState.selectedCtrlIndex = ctrlIndex;
    if (!alreadySelected) {
      renderDesignerLayers();
      renderDesignerInspector();
      renderDesignerCanvas();
    }

    const safeRect = els.phoneSafeArea.getBoundingClientRect();
    if (safeRect.width < 10 || safeRect.height < 10) return;

    designerState.dragState = {
      kind,
      pointerId: e.pointerId,
      ctrlIndex,
      startClientX: e.clientX,
      startClientY: e.clientY,
      origX: ctrl.x,
      origY: ctrl.y,
      origSize: ctrl.size,
      origHeight: ctrl.height,
      safeRect,
      moved: false,
    };

    try {
      e.currentTarget.setPointerCapture(e.pointerId);
    } catch (_) {
      // Synthetic pointer events may not support capture
    }
  }

  function handleCanvasPointerMove(e) {
    const ds = designerState.dragState;
    if (!ds || e.pointerId !== ds.pointerId || !designerState.draft) return;

    const ctrl = designerState.draft.controls[ds.ctrlIndex];
    if (!ctrl) return;

    const dxPx = e.clientX - ds.startClientX;
    const dyPx = e.clientY - ds.startClientY;
    if (Math.abs(dxPx) > 1 || Math.abs(dyPx) > 1) {
      ds.moved = true;
    }

    const { width: W, height: H } = ds.safeRect;
    const minWH = Math.min(W, H);

    if (ds.kind === 'move') {
      const nextX = maybeSnap(clamp(ds.origX + dxPx / W, 0.02, 0.98));
      const nextY = maybeSnap(clamp(ds.origY + dyPx / H, 0.02, 0.98));
      ctrl.x = roundCoord(nextX);
      ctrl.y = roundCoord(nextY);
    } else if (ds.kind === 'resize') {
      if (isSquareControl(ctrl)) {
        // Handle is on bottom-right corner from center -> delta * 2 changes full diameter
        const delta = Math.max(dxPx, dyPx) * 2 / minWH;
        const nextSize = maybeSnap(clamp(ds.origSize + delta, 0.04, 0.85));
        ctrl.size = roundCoord(nextSize);
        ctrl.height = ctrl.size;
      } else {
        const nextW = maybeSnap(clamp(ds.origSize + (dxPx * 2) / W, 0.04, 0.85));
        const nextH = maybeSnap(clamp(ds.origHeight + (dyPx * 2) / H, 0.04, 0.85));
        ctrl.size = roundCoord(nextW);
        ctrl.height = roundCoord(nextH);
      }
    }

    // Fast live DOM update without rebuilding whole canvas mid-drag
    const ctrlEl = els.phoneControlsLayer.querySelector(`[data-ctrl-index="${ds.ctrlIndex}"]`);
    if (ctrlEl) {
      applyControlBoxGeometry(ctrlEl, ctrl, W, H, minWH);
      const chip = ctrlEl.querySelector('.ctrl-coord-chip');
      if (chip) chip.textContent = `${ctrl.x.toFixed(2)}, ${ctrl.y.toFixed(2)}`;
    }

    // Live sync Inspector sliders & header coordinate pill
    els.inspX.value = ctrl.x.toFixed(2);
    els.inspXVal.textContent = ctrl.x.toFixed(2);
    els.inspY.value = ctrl.y.toFixed(2);
    els.inspYVal.textContent = ctrl.y.toFixed(2);
    els.inspSize.value = ctrl.size.toFixed(2);
    els.inspSizeVal.textContent = ctrl.size.toFixed(2);
    els.inspHeight.value = ctrl.height.toFixed(2);
    els.inspHeightVal.textContent = ctrl.height.toFixed(2);
    updateStageCoordReadout();
  }

  function handleCanvasPointerUp(e) {
    const ds = designerState.dragState;
    if (!ds || e.pointerId !== ds.pointerId) return;
    const hadMove = ds.moved;
    designerState.dragState = null;

    if (hadMove) {
      markDesignerDirty();
    }
  }

  function handleDesignerKeydown(e) {
    if (appState.mode !== 'designer' || designerState.viewMode !== 'visual') return;
    if (!els.steamModal.hidden) return;

    const tag = e.target && e.target.tagName ? e.target.tagName.toUpperCase() : '';
    if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT') return;

    const ctrl = getSelectedControl();
    if (!ctrl) return;

    if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'd') {
      e.preventDefault();
      duplicateSelectedControl();
      return;
    }

    if (e.key === 'Delete' || e.key === 'Backspace') {
      e.preventDefault();
      removeSelectedControl();
      return;
    }

    const step = e.shiftKey ? 0.05 : 0.01;
    let nudged = false;
    if (e.key === 'ArrowLeft') {
      ctrl.x = roundCoord(clamp(ctrl.x - step, 0.02, 0.98));
      nudged = true;
    } else if (e.key === 'ArrowRight') {
      ctrl.x = roundCoord(clamp(ctrl.x + step, 0.02, 0.98));
      nudged = true;
    } else if (e.key === 'ArrowUp') {
      ctrl.y = roundCoord(clamp(ctrl.y - step, 0.02, 0.98));
      nudged = true;
    } else if (e.key === 'ArrowDown') {
      ctrl.y = roundCoord(clamp(ctrl.y + step, 0.02, 0.98));
      nudged = true;
    }

    if (nudged) {
      e.preventDefault();
      markDesignerDirty();
      renderDesignerInspector();
      renderDesignerCanvas();
    }
  }

  // ========================================================================
  // YAML SERIALIZER & SCHEMA-V1.1 PARSER (ZERO DEPENDENCIES)
  // ========================================================================

  function layoutToYaml(layout) {
    const lines = [
      `id: ${slugifyId(layout.id) || 'custom_layout'}`,
      `name: ${yamlQuote(layout.name || 'Custom Layout')}`,
      `orientation: ${layout.orientation === 'portrait' ? 'portrait' : 'landscape'}`,
      `imu_profile: ${layout.imu_profile === 'wii_portrait' ? 'wii_portrait' : 'ds4_landscape'}`,
      `description: ${yamlQuote(layout.description || '')}`,
    ];

    const ctrls = Array.isArray(layout.controls) ? layout.controls : [];
    if (ctrls.length === 0) {
      lines.push('controls: []');
    } else {
      lines.push('controls:');
      for (const c of ctrls) {
        const nc = normalizeControl(c);
        lines.push(`  - id: ${nc.id}`);
        lines.push(`    type: ${nc.type}`);
        lines.push(`    binding: ${nc.binding}`);
        lines.push(`    label: ${yamlQuote(nc.label)}`);
        lines.push(`    glyph: ${nc.glyph}`);
        lines.push(`    x: ${fmtYamlNum(nc.x)}`);
        lines.push(`    y: ${fmtYamlNum(nc.y)}`);
        lines.push(`    size: ${fmtYamlNum(nc.size)}`);
        lines.push(`    height: ${fmtYamlNum(nc.height)}`);
        lines.push(`    shape: ${nc.shape}`);
        lines.push(`    accent: ${nc.accent}`);
        if (nc.type === 'trigger' || nc.invert_axis || nc.invert_fill) {
          lines.push(`    invert_axis: ${nc.invert_axis ? 'true' : 'false'}`);
          lines.push(`    invert_fill: ${nc.invert_fill ? 'true' : 'false'}`);
        }
      }
    }
    return lines.join('\n') + '\n';
  }

  function parseLayoutYaml(yamlText) {
    if (typeof yamlText !== 'string' || !yamlText.trim()) {
      throw new Error('YAML document is empty');
    }

    const lines = yamlText.replace(/\r\n/g, '\n').replace(/\r/g, '\n').split('\n');
    const out = {
      id: '',
      name: '',
      orientation: 'landscape',
      imu_profile: 'ds4_landscape',
      description: '',
      builtin: false,
      controls: [],
    };

    let inControls = false;
    let currentCtrl = null;

    for (let i = 0; i < lines.length; i++) {
      const lineNo = i + 1;
      const cleaned = stripYamlComment(lines[i]);
      if (!cleaned.trim()) continue;

      const indent = cleaned.length - cleaned.trimStart().length;
      const trimmed = cleaned.trim();

      if (indent === 0) {
        inControls = false;
        currentCtrl = null;
        const kv = splitYamlKeyVal(trimmed, lineNo);
        if (kv.key === 'controls') {
          if (kv.val === '[]') {
            out.controls = [];
          } else if (kv.val === '') {
            inControls = true;
          } else {
            throw new Error(`Line ${lineNo}: "controls" must be a list`);
          }
        } else {
          out[kv.key] = parseYamlScalar(kv.val);
        }
        continue;
      }

      if (!inControls) {
        throw new Error(`Line ${lineNo}: unexpected indentation outside "controls:"`);
      }

      if (trimmed.startsWith('-')) {
        const rest = trimmed.slice(1).trim();
        currentCtrl = {};
        out.controls.push(currentCtrl);
        if (rest) {
          const kv = splitYamlKeyVal(rest, lineNo);
          currentCtrl[kv.key] = parseYamlScalar(kv.val);
        }
      } else {
        if (!currentCtrl) {
          throw new Error(`Line ${lineNo}: control property before "- " list item`);
        }
        const kv = splitYamlKeyVal(trimmed, lineNo);
        currentCtrl[kv.key] = parseYamlScalar(kv.val);
      }
    }

    if (out.orientation !== 'landscape' && out.orientation !== 'portrait') {
      throw new Error(`Invalid orientation "${out.orientation}" (must be "landscape" or "portrait")`);
    }
    if (out.imu_profile !== 'ds4_landscape' && out.imu_profile !== 'wii_portrait') {
      throw new Error(`Invalid imu_profile "${out.imu_profile}" (must be "ds4_landscape" or "wii_portrait")`);
    }

    const validatedControls = out.controls.map((raw, idx) => {
      if (!raw.type || !VALID_TYPES.includes(String(raw.type))) {
        throw new Error(`Control #${idx + 1}: invalid type "${raw.type || ''}"`);
      }
      if (!raw.binding || !VALID_BINDINGS.includes(String(raw.binding))) {
        throw new Error(`Control #${idx + 1}: invalid binding "${raw.binding || ''}"`);
      }
      const x = Number(raw.x);
      const y = Number(raw.y);
      const size = Number(raw.size);
      if (!Number.isFinite(x) || !Number.isFinite(y) || !Number.isFinite(size)) {
        throw new Error(`Control #${idx + 1} (${raw.id || raw.binding}): x, y, and size must be valid numbers`);
      }
      return normalizeControl(raw, idx);
    });

    out.id = slugifyId(String(out.id || out.name || 'custom_layout')) || 'custom_layout';
    out.name = String(out.name || out.id);
    out.description = String(out.description || '');
    out.controls = validatedControls;
    return out;
  }

  function stripYamlComment(line) {
    let inSingle = false;
    let inDouble = false;
    for (let i = 0; i < line.length; i++) {
      const ch = line[i];
      if (ch === "'" && !inDouble) {
        inSingle = !inSingle;
      } else if (ch === '"' && !inSingle && line[i - 1] !== '\\') {
        inDouble = !inDouble;
      } else if (ch === '#' && !inSingle && !inDouble) {
        if (i === 0 || /\s/.test(line[i - 1])) {
          return line.slice(0, i);
        }
      }
    }
    return line;
  }

  function splitYamlKeyVal(str, lineNo) {
    const colonIdx = str.indexOf(':');
    if (colonIdx <= 0) {
      throw new Error(`Line ${lineNo}: expected "key: value"`);
    }
    return {
      key: str.slice(0, colonIdx).trim(),
      val: str.slice(colonIdx + 1).trim(),
    };
  }

  function parseYamlScalar(raw) {
    if (raw === '' || raw === '~' || raw === 'null') return '';
    if ((raw.startsWith('"') && raw.endsWith('"')) || (raw.startsWith("'") && raw.endsWith("'"))) {
      const inner = raw.slice(1, -1);
      return raw.startsWith('"') ? inner.replace(/\\"/g, '"').replace(/\\\\/g, '\\') : inner.replace(/''/g, "'");
    }
    if (/^-?\d+(\.\d+)?$/.test(raw)) {
      return Number(raw);
    }
    if (raw === 'true') return true;
    if (raw === 'false') return false;
    return raw;
  }

  function yamlQuote(str) {
    const safe = String(str == null ? '' : str).replace(/\\/g, '\\\\').replace(/"/g, '\\"');
    return `"${safe}"`;
  }

  function fmtYamlNum(n) {
    return Number((Number(n) || 0).toFixed(4));
  }

  // ========================================================================
  // LAYOUT NORMALIZATION & HELPERS
  // ========================================================================

  function normalizeLayoutObject(raw) {
    const ctrls = Array.isArray(raw.controls) ? raw.controls.map((c, i) => normalizeControl(c, i)) : [];
    return {
      id: String(raw.id || 'custom_layout'),
      name: String(raw.name || raw.id || 'Untitled Layout'),
      orientation: raw.orientation === 'portrait' ? 'portrait' : 'landscape',
      imu_profile: raw.imu_profile === 'wii_portrait' ? 'wii_portrait' : 'ds4_landscape',
      description: String(raw.description || ''),
      builtin: Boolean(raw.builtin),
      controls: ctrls,
      yaml: typeof raw.yaml === 'string' ? raw.yaml : '',
    };
  }

  function normalizeControl(raw, idx = 0) {
    const type = VALID_TYPES.includes(raw.type) ? raw.type : 'button';
    const binding = VALID_BINDINGS.includes(raw.binding) ? raw.binding : 'cross';
    const defaultShape = type === 'dpad' ? 'cross' : (type === 'trigger' || type === 'touchpad') ? 'rect' : 'circle';
    const shape = VALID_SHAPES.includes(raw.shape) ? raw.shape : defaultShape;
    const size = roundCoord(clamp(Number(raw.size ?? 0.14) || 0.14, 0.04, 0.85));
    const height = roundCoord(clamp(Number(raw.height ?? size) || size, 0.04, 0.85));
    return {
      id: slugifyId(String(raw.id || `${binding}_${idx + 1}`)) || `ctrl_${idx + 1}`,
      type,
      binding,
      label: String(raw.label ?? ''),
      glyph: VALID_GLYPHS.includes(raw.glyph) ? raw.glyph : 'none',
      x: roundCoord(clamp(Number(raw.x ?? 0.5) || 0.5, 0.02, 0.98)),
      y: roundCoord(clamp(Number(raw.y ?? 0.5) || 0.5, 0.02, 0.98)),
      size,
      height,
      shape,
      accent: VALID_ACCENTS.includes(raw.accent) ? raw.accent : 'default',
      invert_axis: Boolean(raw.invert_axis),
      invert_fill: Boolean(raw.invert_fill),
    };
  }

  function buildLayoutPayload(draft) {
    return {
      id: slugifyId(draft.id) || 'custom_layout',
      name: (draft.name || draft.id || 'Custom Layout').trim(),
      orientation: draft.orientation === 'portrait' ? 'portrait' : 'landscape',
      imu_profile: draft.imu_profile === 'wii_portrait' ? 'wii_portrait' : 'ds4_landscape',
      description: draft.description || '',
      controls: (draft.controls || []).map((c, i) => normalizeControl(c, i)),
    };
  }

  function deepCloneLayout(layout) {
    return {
      ...layout,
      controls: (layout.controls || []).map((c) => ({ ...c })),
    };
  }

  function isSquareControl(ctrl) {
    if (!ctrl) return true;
    return ctrl.type === 'dpad'
      || ctrl.type === 'stick'
      || (ctrl.type === 'button' && (ctrl.shape === 'circle' || ctrl.shape === 'cross'));
  }

  function maybeSnap(v) {
    if (!designerState.snapGrid) return v;
    return Math.round(v / 0.02) * 0.02;
  }

  function roundCoord(v) {
    return Math.round(v * 100) / 100;
  }

  function slugifyId(text) {
    return String(text || '')
      .toLowerCase()
      .replace(/[^a-z0-9_-]+/g, '_')
      .replace(/^_+|_+$/g, '')
      .slice(0, 40);
  }

  function makeUniqueLayoutId(base) {
    const root = slugifyId(base) || 'custom_layout';
    const existing = new Set(appState.layouts.map((l) => l.id));
    if (!existing.has(root)) return root;
    for (let n = 2; n < 999; n++) {
      const cand = `${root}_${n}`;
      if (!existing.has(cand)) return cand;
    }
    return `${root}_${Date.now() % 10000}`;
  }

  function makeUniqueControlId(base) {
    const root = slugifyId(base) || 'ctrl';
    const existing = new Set((designerState.draft?.controls || []).map((c) => c.id));
    if (!existing.has(root)) return root;
    for (let n = 2; n < 999; n++) {
      const cand = `${root}_${n}`;
      if (!existing.has(cand)) return cand;
    }
    return `${root}_${Date.now() % 10000}`;
  }

  function showToast(message, kind = 'info') {
    if (!els.toastBanner) return;
    clearTimeout(designerState.toastTimer);
    els.toastText.textContent = message;
    els.toastBanner.className = 'toast-banner';
    if (kind === 'success') {
      els.toastBanner.classList.add('toast-success');
      els.toastLed.className = 'status-led led-mint';
    } else if (kind === 'error') {
      els.toastBanner.classList.add('toast-error');
      els.toastLed.className = 'status-led led-coral';
    } else {
      els.toastLed.className = 'status-led led-amber';
    }
    els.toastBanner.hidden = false;
    designerState.toastTimer = setTimeout(() => {
      els.toastBanner.hidden = true;
    }, 3400);
  }

  function setQrTab(mode) {
    const isPair = mode === 'pair';
    els.tabPair.classList.toggle('active', isPair);
    els.tabPair.setAttribute('aria-selected', isPair ? 'true' : 'false');
    els.tabApk.classList.toggle('active', !isPair);
    els.tabApk.setAttribute('aria-selected', !isPair ? 'true' : 'false');
    els.panelPair.hidden = !isPair;
    els.panelApk.hidden = isPair;
  }

  async function copyTextWithFeedback(text, btn, defaultLabel) {
    if (!text) return;
    let ok = false;
    try {
      if (navigator.clipboard && window.isSecureContext) {
        await navigator.clipboard.writeText(text);
        ok = true;
      }
    } catch (_) {
      ok = false;
    }

    if (!ok) {
      try {
        const ta = document.createElement('textarea');
        ta.value = text;
        ta.style.position = 'fixed';
        ta.style.opacity = '0';
        document.body.appendChild(ta);
        ta.select();
        ok = document.execCommand('copy');
        document.body.removeChild(ta);
      } catch (_) {
        ok = false;
      }
    }

    btn.textContent = ok ? 'COPIED' : 'FAILED';
    setTimeout(() => {
      btn.textContent = defaultLabel;
    }, 1200);
  }

  // ========================================================================
  // UTILITIES
  // ========================================================================

  function latencyClass(ms) {
    if (ms < 12) return 'lat-mint';
    if (ms <= 28) return 'lat-amber';
    return 'lat-coral';
  }

  function latencyColor(ms) {
    if (ms < 12) return '#2DD4BF';
    if (ms <= 28) return '#F59E0B';
    return '#F43F5E';
  }

  function latencyFill(ms) {
    if (ms < 12) return 'rgba(45, 212, 191, 0.24)';
    if (ms <= 28) return 'rgba(245, 158, 11, 0.24)';
    return 'rgba(244, 63, 94, 0.24)';
  }

  function clamp(v, min, max) {
    return v < min ? min : v > max ? max : v;
  }

  function clampInt(v, min, max) {
    const n = Math.round(Number(v) || 0);
    return n < min ? min : n > max ? max : n;
  }

  function formatSigned(val, decimals) {
    const clean = Math.abs(val) < Math.pow(10, -decimals) * 0.5 ? 0 : val;
    const sign = clean >= 0 ? '+' : '';
    return `${sign}${clean.toFixed(decimals)}`;
  }

  function formatBytes(bytes) {
    if (bytes >= 1024 * 1024) return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
    if (bytes >= 1024) return `${(bytes / 1024).toFixed(0)} KB`;
    return `${bytes} B`;
  }

  // ========================================================================
  // BOOTSTRAP
  // ========================================================================

  function init() {
    cacheElements();
    buildSlotRack();
    wireControls();
    fetchInitialStatus();
    fetchLayouts();
    connectWebSocket();
    requestAnimationFrame(renderLoop);
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', init);
  } else {
    init();
  }
})();
