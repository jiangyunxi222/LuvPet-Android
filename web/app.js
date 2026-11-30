"use strict";

const $ = (selector) => document.querySelector(selector);
const native = window.AndroidPet;
const pet = new URLSearchParams(location.search).get("pet") === "1";
const wallpaper = new URLSearchParams(location.search).get("wallpaper") === "1";
let wallpaperVisible = true;
let wallpaperFrameTimer;
const names = { action: "动作", expression: "表情", costume: "衣装", voice: "语音" };
const view = { session: null, costume: null, model: null, app: null, generation: 0, tab: "action" };
const caption = $("#caption");
const sceneTouchFrames = $("#scene-touch-frames");
const previewTouchToggle = $("#preview-show-touch-frames");
const previewGestureToggle = $("#preview-gesture-lock");
const previewGestureShortcut = $("#preview-gesture-shortcut");
const previewGestureShortcuts = [previewGestureShortcut, $("#fullscreen-gesture-shortcut")];
let previewGestureShortcutTimer;
let previewGestureShortcutPressed = false;
const captionToggles = [$("#caption-cards"), $("#scene-caption-cards")];
const touchMenuToggles = [$("#touch-menu"), $("#scene-touch-menu")];
const nativeMenuToggles = [$("#native-menu"), $("#scene-native-menu")];
previewTouchToggle.checked = localStorage.getItem("previewTouchFrames") === "true";
previewGestureToggle.checked = localStorage.getItem("previewGestureLock") === "true";
let sceneTouchColor;
let captionCardsEnabled = native.captionCardsEnabled();
let touchMenuEnabled = native.touchMenuEnabled();
let thirdPartyMenuEnabled = native.thirdPartyMenuEnabled();
let nativeMenuEnabled = native.nativeMenuEnabled();
const captionStage = $("#stage");
const petMenu = $("#pet-menu");
const petMenuButton = $("#pet-menu-button");
const shortcutIdleTime = 2500;
let shortcutMenuTimer;
if (wallpaper) {
  petMenu.setAttribute("aria-label", "壁纸菜单");
  petMenuButton.setAttribute("aria-label", "壁纸菜单");
} else if (!pet) {
  captionStage.append(petMenuButton);
  petMenuButton.setAttribute("aria-label", "快捷菜单");
}
const viewerMenuElement = $("#viewer-menu");
let viewerMenuPage, viewerMenuBounds, viewerMenuModel, viewerMenuAnchor;
const settings = $("#settings");
window.viewerInteraction.setBirthdaySource(() => native.workshopBirthday?.());
const birthdayDialog = $("#workshop-birthday-settings");
const birthdayForm = $("#workshop-birthday-form");
const birthdayError = $("#workshop-birthday-error");
const birthdayClear = $("#clear-workshop-birthday");
function refreshWorkshopBirthday() {
  const value = native.workshopBirthday?.() || "";
  const [month = "", day = ""] = value.split("-");
  $("#workshop-birthday-value").textContent = value ? Number(month) + "月" + Number(day) + "日" : "未设置";
  birthdayForm.elements.month.value = month;
  birthdayForm.elements.day.value = day;
  birthdayClear.hidden = !value;
  birthdayError.hidden = true;
}
function saveWorkshopBirthday(value) {
  if (!native.setWorkshopBirthday?.(value)) {
    birthdayError.textContent = "无法保存生日，请重试。";
    birthdayError.hidden = false;
    return;
  }
  refreshWorkshopBirthday();
  birthdayDialog.close();
}
refreshWorkshopBirthday();
$("#open-workshop-birthday").onclick = () => {
  refreshWorkshopBirthday();
  birthdayDialog.showModal();
};
birthdayForm.oninput = () => { birthdayError.hidden = true; };
birthdayForm.onsubmit = event => {
  event.preventDefault();
  const {month, day} = birthdayForm.elements;
  const date = [month, day].map(input => input.value.trim().padStart(2, "0")).join("-");
  if (!window.viewerInteraction.validBirthday(date)) {
    birthdayError.textContent = "请输入有效的月份和日期。";
    birthdayError.hidden = false;
    return;
  }
  saveWorkshopBirthday(date);
};
birthdayClear.onclick = () => saveWorkshopBirthday("");
const appPrompt = $("#app-prompt");
let promptId, promptCallback, noticeTimer;
let panelLoadSequence = 0;
let wallpaperPanelReloading = false;
let wallpaperEditorPreset;
let desktopCrop;
let desktopModelScale = 1, desktopRasterScale = 1;
let desktopRotation = 0;
let desktopMoving = false;
let desktopGaze;
let desktopGazeTimer;
const captionDrag = enableCaptionDrag(caption, desktopControlArea, (rect) => {
  if (pet) reportPetBounds("caption", rect);
});
const playback = createPlaybackScheduler(
  () => ownsPlayback() && !view.session?.limited && Boolean(view.model && view.costume) && $("#loading").hidden,
  runDueLoop
);
const loops = playback.active;
let pendingAction;
const panelActionRuns = new Map();
let panelPlaybackActive = false, wallpaperPlaybackActive = false;
let favoriteIds = new Set();
let showFavorites = false;
let overlayVisible = false;
let controlsCollapsed = localStorage.getItem("controlsCollapsed") === "true";
let controlsTransition;
let panelTransition;
let busy = false;
let wallpaperApplied = false;
let wallpaperChanging = false;
let audioContext, audioNode, analyser, voiceGain, samples;
let viewerVoice = false;
const viewerSounds = new Map();
const mutedViewerChannels = new WeakMap();
let voiceEndsAt = 0;
let voiceGeneration = 0;
let viewerCaptionTimer, viewerCaptionRevision = 0;
let mouth = 0;
let engines;
const performanceCursor = new Map();
const previewControlTimers = new Map();
const reportedControls = new Map();
document.documentElement.classList.toggle("pet", pet);
document.documentElement.classList.toggle("app-panel", !pet && !wallpaper);
window.setPanelInsets = (...insets) => {
  for (const [index, edge] of ["top", "right", "bottom", "left"].entries()) {
    document.documentElement.style.setProperty("--panel-" + edge, insets[index] + "px");
  }
};
document.documentElement.classList.toggle("wallpaper", wallpaper);
if (pet) {
  setDesktopScale(native.desktopScale());
  desktopRotation = native.desktopRotation();
}

const modelBase = session => "/media/" + session.version + "/";
const asset = (path, base = modelBase(view.session)) =>
  new URL(path.split("/").map(encodeURIComponent).join("/"), location.origin + base).href;

async function data(url) {
  const response = await fetch(url);
  if (!response.ok) throw new Error("模型资源读取失败");
  return response.json();
}

function script(url) {
  return new Promise((resolve, reject) => {
    const tag = document.createElement("script");
    tag.src = url;
    tag.onload = resolve;
    tag.onerror = () => { tag.remove(); reject(new Error("Live2D 运行库加载失败")); };
    document.head.append(tag);
  });
}

function loadEngine(legacy) {
  if (!engines || (legacy && !engines.legacy)) {
    const previous = engines?.ready;
    const engine = { legacy };
    engines = engine;
    engine.ready = (async () => {
      await previous;
      const core = [];
      if (!window.PIXI) core.push(script("/pixi.min.js"));
      if (!window.Live2DCubismCore) core.push(script("/runtime/live2dcubismcore.min.js"));
      if (legacy && !window.Live2D) core.push(script("/runtime/live2d.min.js"));
      await Promise.all(core);
      await script(legacy ? "/index.min.js" : "/cubism4.min.js");
      if (!window.PIXI?.live2d) throw new Error("Live2D 渲染器不可用");
    })().catch((error) => { if (engines === engine) engines = null; throw error; });
  }
  return engines.ready;
}

function reportError(text) {
  $("#status").textContent = text;
  $("#status").classList.add("error");
  $("#status").hidden = false;
}

function importProgress(on) {
  busy = on;
  $("#replace").disabled = $("#choose").disabled = on;
  $("#welcome-workshop").disabled = on;
  $("#toggle").disabled = on || !view.model;
  updateWallpaperButton();
  $("#status").classList.remove("error");
  $("#status").textContent = on ? "正在导入模型…" : "";
  $("#status").hidden = !on;
}

function petStatus(showing, visible, homeOnly) {
  const button = $("#toggle");
  button.setAttribute("aria-pressed", String(showing));
  button.title = showing ? "退出桌宠" : "显示桌宠";
  button.disabled = busy || !view.model;
  updateWallpaperButton();
  refreshPetPlacement(homeOnly);
  if (homeOnly) $("#usage-access").hidden = true;
  if (overlayVisible === visible) return;
  overlayVisible = visible;
  if (pet && !visible && !petMenu.hidden) showPetMenu(false);
  if (pet && !visible) closeViewerMenu();
  if (pet) updateThirdPartyMenuButton();
  updateLoopOwner();
}

function updateWallpaperButton() {
  const button = $("#apply-wallpaper");
  button.disabled = busy || wallpaperChanging || (!view.model && !wallpaperApplied);
  button.setAttribute("aria-pressed", String(wallpaperApplied));
  button.setAttribute("aria-busy", String(wallpaperChanging));
  button.title = wallpaperChanging ? "正在设置壁纸" : wallpaperApplied ? "退出壁纸" : "显示壁纸";
  $("#welcome-wallpaper").disabled = wallpaperChanging;
  $("#scene-apply").disabled = busy || wallpaperChanging || !view.model;
  $("#scene-apply").setAttribute("aria-busy", String(wallpaperChanging));
}
window.setHomeWallpaperState = (applied, changing) => {
  wallpaperApplied = applied;
  wallpaperChanging = changing;
  updateWallpaperButton();
};

window.setPermissionStatus = (overlay, usage, wallpaperMode) => {
  for (const [id, granted] of [["overlay", overlay], ["usage", usage]]) {
    const status = $("#perm-" + id);
    status.dataset.status = granted ? "allowed" : "off";
    status.textContent = granted ? "已开启" : "未开启";
  }
  const wallpaperState = {
    enabled: "已开启", disabled: "未开启", system: "系统中查看", unsupported: "不支持",
  };
  $("#perm-wallpaper").textContent = wallpaperState[wallpaperMode] || wallpaperState.system;
  $("#perm-wallpaper").dataset.status = wallpaperMode === "enabled" ? "allowed" : "off";
};

function updateControlsVisibility() {
  const limited = view.session?.limited;
  $("#pure-preview-row").hidden = !view.session;
  $("#pure-preview-toggle").checked = controlsCollapsed;
  $("#favorite-interactions-row").hidden = limited;
  $("#open-performance").hidden = !view.session || limited;
  $("#controls").hidden = limited || controlsCollapsed;
  document.documentElement.classList.toggle("preview-only", !pet && (limited || controlsCollapsed));
  const immersive = !pet && !wallpaper && !!view.session
    && (controlsCollapsed || document.documentElement.classList.contains("scene-edit"));
  if (document.documentElement.classList.contains("immersive-preview") !== immersive) {
    document.documentElement.classList.toggle("immersive-preview", immersive);
    native.immersivePreview(immersive);
    window.sceneLayers?.render();
  }
  revealPreviewControls();
  revealPanelGestureShortcut();
  if (!pet && !wallpaper) window.sceneLayers?.updateTiltPreview();
}

function setControlsCollapsed(collapsed, animate = false) {
  if (controlsCollapsed === collapsed || controlsTransition || panelTransition) return;
  const apply = () => {
    controlsCollapsed = collapsed;
    localStorage.setItem("controlsCollapsed", String(collapsed));
    updateControlsVisibility();
    view.app?.syncCanvas();
  };
  if (!animate || matchMedia("(prefers-reduced-motion: reduce)").matches) {
    apply();
    return;
  }
  if (!document.startViewTransition) {
    apply();
    $("#stage").animate([{opacity: .65}, {opacity: 1}], {duration: 160, easing: "ease-out"});
    return;
  }
  const root = document.documentElement;
  root.classList.add("preview-transition");
  controlsTransition = document.startViewTransition(apply);
  controlsTransition.ready.catch(() => {});
  controlsTransition.finished.catch(() => {}).finally(() => {
    controlsTransition = null;
    root.classList.remove("preview-transition");
  });
}

function transitionPanel(update, afterFrame) {
  if (pet || wallpaper || document.hidden || controlsTransition ||
      matchMedia("(prefers-reduced-motion: reduce)").matches) {
    update();
    return;
  }
  if (!document.startViewTransition) {
    update();
    if (view.model) $("#stage").animate([{opacity: .78}, {opacity: 1}], {duration: 180, easing: "ease-out"});
    return;
  }
  panelTransition?.skipTransition();
  const root = document.documentElement;
  root.classList.add("panel-transition");
  const pending = document.startViewTransition(() => {
    update();
    return afterFrame?.();
  });
  panelTransition = pending;
  pending.ready.catch(() => {});
  pending.finished.catch(() => {}).finally(() => {
    if (panelTransition !== pending) return;
    panelTransition = null;
    root.classList.remove("panel-transition");
  });
  return pending.updateCallbackDone;
}

function revealPreviewControls(edge) {
  const root = document.documentElement;
  for (const side of edge ? [edge] : ["top", "bottom"]) {
    const hidden = "preview-" + side + "-hidden";
    clearTimeout(previewControlTimers.get(side));
    root.classList.remove(hidden);
    if (root.classList.contains("immersive-preview")) {
      previewControlTimers.set(side, setTimeout(() => root.classList.add(hidden), 2600));
    }
  }
}

function revealPanelGestureShortcut(held = false) {
  clearTimeout(previewGestureShortcutTimer);
  if (pet || wallpaper || !view.model || document.documentElement.matches(".immersive-preview, .scene-edit")) return;
  previewGestureShortcut.classList.remove("preview-lock-idle");
  if (!held) {
    previewGestureShortcutTimer = setTimeout(() => previewGestureShortcut.classList.add("preview-lock-idle"), shortcutIdleTime);
  }
}

function title(text) {
  $("#name").textContent = text;
  document.title = text + " · LuvPet";
}

function beginPanelLoad() {
  const ticket = ++panelLoadSequence;
  if (!pet && !wallpaper) {
    native.panelLoading(ticket);
  }
  return ticket;
}

function finishPanelLoad(ticket, ready) {
  if (pet || wallpaper) return;
  requestAnimationFrame(() => {
    if (ticket !== panelLoadSequence) return;
    native.panelFrameReady(ticket, ready);
  });
}

function clearPlayer() {
  closeViewerMenu();
  cancelPlayback();
  native.setViewerShakeEnabled?.(false);
  ++view.generation;
  cancelViewerItem();
  for (const model of view.app?.stage.removeChildren() || []) model.destroy({ children: true });
  releaseRoleLayers(view.roleLayerDisplay);
  view.roleLayerDisplay = null;
  viewerSubmodels.clear();
  view.session = view.model = view.costume = view.roleTouch = null;
  window.spineWorkshop.showAppearanceControls($("#spine-appearance"), null);
  view.viewerCostume = view.viewerParameters = null;
  $("#player").hidden = $("#replace").hidden = true;
  $("#welcome").hidden = false;
  updateControlsVisibility();
}

function loadRoleViewer(session, variables) {
  return session.viewerPackage && !session.catalog.costumes[0]?.spine
    ? window.viewerInteraction.load(asset("plain/viewer.json", modelBase(session)), session.viewerControls,
      session.workshopBase === true, variables)
    : null;
}

function readWorkshopVariables(session, preset) {
  try {
    return JSON.parse(preset ? preset.settings?.["workshop-variables"] || "{}" : native.workshopVariables(session.version));
  } catch (error) {
    console.warn("Cannot restore workshop variables", error);
    return {};
  }
}

function workshopVariableStorage(session, preset) {
  if (!session.viewerPackage) return undefined;
  return {
    saved: readWorkshopVariables(session, preset),
    update: !preset && !wallpaper
      ? (scope, changes) => native.saveWorkshopVariables(session.version, scope, JSON.stringify(changes))
      : undefined,
  };
}

async function refreshModel(present) {
  const ticket = beginPanelLoad();
  let ready = false;
  try {
    const preset = wallpaperEditorPreset;
    const session = await data(preset ? "/wallpaper-model/" + encodeURIComponent(preset.model) : "/session");
    if (!session) {
      if (preset) return false;
      if (present) await present(clearPlayer);
      else clearPlayer();
      native.reportModelRendering?.("empty");
      importProgress(false);
      ready = true;
      return true;
    }
    if (!preset && !pet && !wallpaper) {
      window.sceneLayers?.selectCharacterModel(session.version, view.placementModel);
      view.placementModel = session.version;
    }
    if (pet && view.session?.version !== session.version) desktopRotation = native.desktopRotation();
    cancelPlayback();
    closeViewerMenu();
    view.session = session;
    view.viewer = await loadRoleViewer(session, session.catalog.costumes[0]?.spine ? undefined : workshopVariableStorage(session, preset));
    const savedOutfit = wallpaper ? native.wallpaperViewerOutfit() : preset?.outfit;
    view.viewerOutfit = view.viewer?.select(savedOutfit);
    view.viewerCostume = view.roleTouch = null;
    showFavorites = false;
    const catalog = session.catalog;
    favoriteIds = readFavoriteIds();
    $("#welcome").hidden = true;
    $("#player").hidden = false;
    $("#replace").hidden = false;
    updateControlsVisibility();
    petMenuButton.hidden = petMenu.hidden = true;
    if (pet || wallpaper) hideShortcutMenuButton();
    if (pet) {
      reportPetBounds("menu", null);
      reportPetBounds("menuButton", null);
    }
    document.querySelectorAll("#pet-menu [data-loop], #pet-reset").forEach((button) => {
      button.hidden = session.limited;
    });
    title(catalog.name);
    const savedCostume = preset?.costume ?? native.costume(catalog.id || "");
    const attached = savedOutfit && catalog.costumes.find(item => item.viewerActor === savedOutfit);
    const legacyNumber = session.viewerRecoveredWorkbench && (wallpaper || preset || savedCostume < 0)
      ? view.viewer?.variables.get("selected_costume") : undefined;
    const legacyOutfit = Number.isInteger(legacyNumber) && catalog.costumes.find(item => item.viewerCostumeNumber === legacyNumber);
    const selected = attached || legacyOutfit || catalog.costumes.find(item => item.id === savedCostume || item.aliasIds?.includes(savedCostume));
    setTab("action");
    ready = await selectCostume(selected || catalog.costumes[0], present);
    if (ready && !preset) window.cacheModelPreview?.(session.version, session).catch(console.error);
    updateThirdPartyMenuButton();
    updateTouchMenuSetting();
    importProgress(false);
    petStatus(native.petShowing(), native.petVisible(), native.homeOnly());
    if (ready && !preset && !pet && !wallpaper && window.openModelLibrary
        && native.takeWorkshopModelResult?.(session.version)) {
      window.openModelLibrary();
    }
  } catch (error) {
    importProgress(false);
    native.reportModelRendering?.("error");
    reportError(error.message);
    console.error(error);
  } finally {
    finishPanelLoad(ticket, ready);
  }
  return ready;
}

window.reloadWallpaperPanel = async (request) => {
  wallpaperPanelReloading = true;
  playback.arm();
  let ready = false;
  try {
    await playback.costumeChange?.catch(() => {});
    ready = await refreshModel();
  } catch (error) {
    reportError(error.message);
    console.error(error);
  }
  requestAnimationFrame(() => requestAnimationFrame(() => native.wallpaperPanelReady(request, ready)));
};

window.finishWallpaperPanelReload = () => {
  wallpaperPanelReloading = false;
  playback.arm();
};

function preview(raw, costume, file, session) {
  if (session.limited) {
    const refs = raw.FileReferences || raw;
    const prefix = file.substring(0, file.lastIndexOf("/") + 1);
    const path = (key) => { if (refs[key]) refs[key] = new URL(refs[key].split("/").map(encodeURIComponent).join("/"), prefix).href; };
    for (const key of ["Moc", "model", "Physics", "physics", "Pose", "pose"]) path(key);
    const textureKey = raw.FileReferences ? "Textures" : "textures";
    refs[textureKey] = refs[textureKey].map((item) => new URL(item.split("/").map(encodeURIComponent).join("/"), prefix).href);
    return raw;
  }
  const modern = Boolean(raw.FileReferences);
  const refs = raw.FileReferences || raw;
  const key = (upper, lower) => modern ? upper : lower;
  const groups = refs[key("Motions", "motions")] || {};
  const startup = groups[key("Start", "start")]?.[0];
  const textureKey = key("Textures", "textures");
  const mocKey = key("Moc", "model");
  const fileKey = key("File", "file");
  const modelAsset = path => asset(path, modelBase(session));
  const textures = refs[textureKey].slice();
  for (const [, index, replacement] of (startup?.[key("PostCommand", "post_command")] || "")
    .matchAll(/replace_tex (\d+) ([^;\s]+)/g)) {
    if (textures[index] !== undefined) textures[index] = replacement;
  }
  const motions = {};
  const sourceFades = session.catalog.motionFadePolicy === "source";
  const fade = (item) => sourceFades ? {
    [key("FadeInTime", "fade_in")]: item.fadeIn / (modern ? 1000 : 1),
    [key("FadeOutTime", "fade_out")]: item.fadeOut / (modern ? 1000 : 1),
  } : {};
  for (const item of costume.actions || []) {
    motions["page_" + item.id] = [{ [fileKey]: modelAsset(item.file), ...fade(item) }];
  }
  const idle = key("Idle", "idle");
  if (groups[idle]?.[0]?.[fileKey]) motions[idle] = [{ [fileKey]: modelAsset(groups[idle][0][fileKey]) }];
  const expressions = (costume.expressions || []).filter((item) => item.file).map((item) =>
    ({ [key("Name", "name")]: String(item.id), [fileKey]: modelAsset(item.file) }));
  const normalized = {
    [mocKey]: modelAsset(refs[mocKey]),
    [textureKey]: textures.map(modelAsset),
    [key("Motions", "motions")]: motions,
    [key("Expressions", "expressions")]: expressions,
  };
  for (const field of [key("Physics", "physics"), key("Pose", "pose")]) {
    if (refs[field]) normalized[field] = modelAsset(refs[field]);
  }
  const controllers = raw[key("Controllers", "controllers")];
  const controller = controllers?.[key("LipSync", "lip_sync")];
  const lip = window.viewerInteraction.resolveLipSync(controller, raw[key("Groups", "groups")]);
  const metadata = modern ? { Version: 3, FileReferences: normalized } : { version: "Live2DViewerEX", ...normalized };
  metadata.pageMouthIds = lip.ids;
  if (modern && lip.motionIds.length) {
    metadata.Groups = [{ Target: "Parameter", Name: "LipSync", Ids: lip.motionIds }];
  }
  return metadata;
}

function makeWebGLContext(canvas) {
  const attributes = { alpha: true, stencil: true, antialias: true, preserveDrawingBuffer: true };
  const context = canvas.getContext("webgl2", attributes)
    || canvas.getContext("webgl", attributes)
    || canvas.getContext("webgl", { ...attributes, antialias: false });
  if (!context) throw new Error("此设备的 Android WebView 无法创建 WebGL 画布");
  return context;
}

function makeRenderer() {
  const stage = $("#canvas");
  const canvas = document.createElement("canvas");
  const context = makeWebGLContext(canvas);
  const maxSide = Math.min(context.getParameter(context.MAX_RENDERBUFFER_SIZE), context.getParameter(context.MAX_TEXTURE_SIZE));
  const [maxWidth, maxHeight] = Array.from(context.getParameter(context.MAX_VIEWPORT_DIMS), value => Math.min(value, maxSide));
  const qualityLevels = [
    { supersampling: 1, extraPixels: 0, mask: 1024 },
    { supersampling: 1.25, extraPixels: 1_200_000, mask: 1536 },
    { supersampling: 1.5, extraPixels: 3_000_000, mask: 2048 },
    { supersampling: 2, extraPixels: 6_000_000, mask: 3072 },
  ];
  function qualityLevel(width) {
    if (pet) return width * (devicePixelRatio || 1) * desktopRasterScale >= 640 ? 1 : 0;
    const zoom = view.sceneCharacterTransform?.scale ?? 1;
    if (zoom >= 12) return 3;
    if (zoom >= 4) return 2;
    return zoom >= 1.25 ? 1 : 0;
  }
  function resolutionFor(width, height, level) {
    const nativeResolution = (devicePixelRatio || 1) * desktopRasterScale;
    if (!width || !height) return nativeResolution;
    const { supersampling, extraPixels } = qualityLevels[level];
    // Increase edge detail at large zoom within the framebuffer and GPU budgets.
    const target = Math.min(nativeResolution * supersampling,
      Math.sqrt(nativeResolution ** 2 + extraPixels / (width * height)));
    return Math.min(target, maxWidth / width, maxHeight / height);
  }
  let quality = qualityLevel(stage.clientWidth);
  // Some Android GPU configurations support WebGL 2 while blocking WebGL 1.
  const renderer = new PIXI.Renderer({
    view: canvas, context,
    width: stage.clientWidth, height: stage.clientHeight,
    backgroundAlpha: 0, resolution: resolutionFor(stage.clientWidth, stage.clientHeight, quality),
    autoDensity: !pet, antialias: context.getContextAttributes().antialias, preserveDrawingBuffer: true,
  });
  const contents = new PIXI.Container();
  stage.append(canvas);
  let pinching = false;
  let resizeTimer;
  let qualityTimer;
  const readAlpha = makeAlphaSampler(canvas);
  const sampleTouchMask = pet ? makeTouchSampler(readAlpha) : null;
  let refreshTouchMask = false;
  let desktopRotationPending = false;
  const ticker = PIXI.Ticker.shared;
  ticker.add(() => {
    if ((wallpaper && !wallpaperVisible) || (!wallpaper && document.hidden)) return;
    // Composite the previous frame during movement unless the rotation or gaze is changing.
    if (desktopRotationPending) {
      desktopRotationPending = false;
      placeModel();
    } else if (pet && desktopMoving) {
      const focus = view.model?.internalModel?.focusController;
      if (!focus || focus !== desktopGaze) return;
      const tracking = view.viewerParameters;
      const settling = tracking ? tracking.gazePending()
        : Math.abs(focus.targetX - focus.x) >= .01 || Math.abs(focus.targetY - focus.y) >= .01;
      if (!settling) return;
    }
    renderer.render(contents);
    if (!sceneTouchFrames.hidden) drawSceneTouchFrames(renderer.screen);
    if (sampleTouchMask && overlayVisible && view.model && !desktopMoving) {
      sampleTouchMask(view.model, refreshTouchMask);
      refreshTouchMask = false;
    }
  }, undefined, PIXI.UPDATE_PRIORITY.LOW);
  const modelMasks = new WeakMap();
  function syncMask(model) {
    return window.viewerRuntime.setModelClippingMask(model, context, qualityLevels[quality].mask,
      maxSide, modelMasks.get(model));
  }
  function prepareModel(model, packed) {
    if (model.spineWorkshop) return;
    window.viewerRuntime.setModelTextureFiltering(model, renderer, packed?.textureAnisotropy, 4);
    if (packed?.clippingMask) modelMasks.set(model, packed.clippingMask);
    syncMask(model);
  }
  function syncCanvas() {
    const { clientWidth: width, clientHeight: height } = stage;
    if (!width || !height) return;
    if (!pinching) quality = qualityLevel(width);
    const resolution = resolutionFor(width, height, quality);
    const layoutChanged = Math.abs(renderer.screen.width - width) >= 1 ||
        Math.abs(renderer.screen.height - height) >= 1;
    const resized = renderer.resolution !== resolution || layoutChanged;
    const maskChanged = syncMask(view.model);
    if (resized) {
      renderer.resolution = resolution;
      renderer.resize(width, height);
      if (layoutChanged) placeModel();
    }
    // Present a complete frame in the same turn as the drawing buffer resize.
    if (resized || maskChanged) renderer.render(contents);
  }
  function scheduleQualitySync() {
    clearTimeout(qualityTimer);
    if (!pinching && qualityLevel(stage.clientWidth) !== quality) qualityTimer = setTimeout(syncCanvas, 140);
  }
  function setScenePinching(active) {
    pinching = active;
    scheduleQualitySync();
  }
  function scheduleCanvasSync() {
    if (pet) {
      clearTimeout(resizeTimer);
      // CSS scales the existing transparent frame while Android tracks two fingers.
      if (!desktopMoving) resizeTimer = setTimeout(syncCanvas, 80);
    } else syncCanvas();
  }
  if (pet) window.setDesktopGesture = (moving, zooming) => {
    desktopMoving = moving;
    pinching = zooming;
    if (!moving) {
      refreshTouchMask = true;
      desktopRasterScale = desktopModelScale;
      captionDrag.layout();
      updateThirdPartyMenuButton();
    }
    scheduleCanvasSync();
  };
  const resize = new ResizeObserver(() => {
    scheduleCanvasSync();
    positionPetMenu();
    if (pet) reportShortcutMenuBounds();
  });
  resize.observe(stage);
  const pause = () => { ticker.autoStart = false; ticker.stop(); };
  if (wallpaper ? !wallpaperVisible : !pet && !panelPlaybackActive) pause();
  return { renderer, stage: contents, screen: renderer.screen, readAlpha, syncCanvas,
    prepareModel, scheduleQualitySync, setScenePinching, pause, resume: () => ticker.start(),
    requestDesktopRotation: () => { desktopRotationPending = true; } };
}

const touchColumns = 40, touchRows = 58;
function makeAlphaSampler(canvas) {
  const sample = document.createElement("canvas");
  sample.width = touchColumns;
  sample.height = touchRows;
  const pixels = sample.getContext("2d", { willReadFrequently: true });
  return (point) => {
    if (point) {
      const x = Math.floor(point.x * canvas.width);
      const y = Math.floor(point.y * canvas.height);
      pixels.clearRect(0, 0, 1, 1);
      pixels.drawImage(canvas, x, y, 1, 1, 0, 0, 1, 1);
      return pixels.getImageData(0, 0, 1, 1).data[3];
    }
    pixels.clearRect(0, 0, touchColumns, touchRows);
    pixels.drawImage(canvas, 0, 0, touchColumns, touchRows);
    return pixels.getImageData(0, 0, touchColumns, touchRows).data;
  };
}

function makeTouchSampler(readAlpha) {
  let lastSample = 0, lastMask = "", lastModel;
  return (model, refresh) => {
    const now = performance.now();
    if (!refresh && now - lastSample < 145) return;
    lastSample = now;
    const data = readAlpha();
    let mask = "";
    for (let i = 3; i < data.length; i += 4) mask += data[i] >= 28 ? "1" : "0";
    // A blank frame during a surface update should not erase the last usable touch outline.
    if (!mask.includes("1")) return;
    const changedModel = model !== lastModel;
    if (refresh || mask !== lastMask || changedModel) {
      native.modelTouchMask(mask, changedModel, desktopRotation);
      lastMask = mask;
      lastModel = model;
    }
  };
}

function fitVisibleModel(width, height) {
  const { model, app } = view;
  const previous = view.visibleFit;
  if (previous?.model === model && Math.abs(previous.aspect - width / height) < .006) {
    model.scale.set(previous.scale * width);
    model.position.set(previous.x * width, previous.y * height);
    return { top: previous.top * height, height: previous.height * height };
  }
  const planes = view.roleLayerDisplay?.planes || [];
  for (const plane of planes) plane.renderable = false;
  try { app.renderer.render(app.stage); }
  finally { for (const plane of planes) plane.renderable = true; }
  const data = app.readAlpha();
  let left = touchColumns, right = 0, top = touchRows, bottom = 0;
  for (let row = 0; row < touchRows; row++) {
    for (let col = 0; col < touchColumns; col++) {
      if (data[(row * touchColumns + col) * 4 + 3] < 28) continue;
      left = Math.min(left, col);
      right = Math.max(right, col + 1);
      top = Math.min(top, row);
      bottom = Math.max(bottom, row + 1);
    }
  }
  if (right - left < 2 || bottom - top < 2) return;
  const centerX = (left + right) * width / (2 * touchColumns);
  const centerY = (top + bottom) * height / (2 * touchRows);
  const zoom = Math.min(.86 * touchColumns / (right - left), .86 * touchRows / (bottom - top), 2.4);
  model.scale.set(model.scale.x * zoom);
  model.position.set(width / 2 + (model.position.x - centerX) * zoom,
    height / 2 + (model.position.y - centerY) * zoom);
  const fittedHeight = (bottom - top) * height * zoom / touchRows;
  const fittedTop = (height - fittedHeight) / 2;
  view.visibleFit = {
    model, aspect: width / height, scale: model.scale.x / width,
    x: model.position.x / width, y: model.position.y / height, top: fittedTop / height, height: fittedHeight / height,
    width: (right - left) / touchColumns * zoom,
  };
  return { top: fittedTop, height: fittedHeight };
}

function placeModel() {
  if (!view.model) return;
  const { width, height } = view.app.screen;
  const bounds = view.bounds;
  if (!bounds?.width || !bounds.height) return;
  const fitVisible = pet || wallpaper || document.documentElement.classList.contains("immersive-preview");
  const transform = view.sceneCharacterTransform;
  const authored = !pet && (!transform || transform.useModelPlacement)
    ? window.viewerRuntime.workshopPlacement(view.viewerCostume, view.model, height) : undefined;
  const scale = authored?.scale ?? Math.min(width * (fitVisible ? .72 : .91) / bounds.width,
    height * (fitVisible ? .66 : .96) / bounds.height);
  const centered = fitVisible || Boolean(authored);
  const x = width * .5 + (authored?.x ?? 0);
  const y = height * (centered ? .5 : .985) + (authored?.y ?? 0);
  view.model.scale.set(scale);
  view.model.angle = 0;
  view.model.anchor.set(.5, centered ? .5 : 1);
  view.model.position.set(x, y);
  if (fitVisible && !authored) fitVisibleModel(width, height);
  if (transform || desktopRotation) {
    const { scale: zoom = 1, x: offsetX = 0, y: offsetY = 0, rotation = desktopRotation } = transform || {};
    const radians = rotation * Math.PI / 180;
    const cos = Math.cos(radians), sin = Math.sin(radians);
    let adjustedZoom = zoom;
    const fit = view.visibleFit;
    if (pet && rotation && fit?.model === view.model) {
      // Keep the rotated character inside the transparent pet viewport.
      const fitWidth = fit.width * width, fitHeight = fit.height * height;
      const rotatedWidth = Math.abs(cos) * fitWidth + Math.abs(sin) * fitHeight;
      const rotatedHeight = Math.abs(sin) * fitWidth + Math.abs(cos) * fitHeight;
      adjustedZoom = Math.min(zoom, width * .96 / rotatedWidth, height * .96 / rotatedHeight);
    }
    const centerX = width / 2, centerY = height / 2;
    const dx = view.model.position.x - centerX, dy = view.model.position.y - centerY;
    view.model.scale.set(view.model.scale.x * adjustedZoom);
    view.model.angle = rotation;
    view.model.position.set(centerX + width * offsetX + (dx * cos - dy * sin) * adjustedZoom,
      centerY + height * offsetY + (dx * sin + dy * cos) * adjustedZoom);
  }
  positionViewerSubmodels();
  for (const plane of view.roleLayerDisplay?.planes || []) {
    plane.position.copyFrom(view.model.position);
    plane.scale.copyFrom(view.model.scale);
    plane.pivot.copyFrom(view.model.pivot);
    plane.rotation = view.model.rotation;
  }
  if (usesThirdPartyMenu() && !desktopMoving) updateThirdPartyMenuButton();
}

function setSceneCharacterTransform({ scale, x, y, rotation = 0, useModelPlacement = false }) {
  const previous = view.sceneCharacterTransform;
  if (previous?.scale === scale && previous.x === x && previous.y === y &&
      previous.rotation === rotation && previous.useModelPlacement === useModelPlacement) return;
  view.sceneCharacterTransform = { scale, x, y, rotation, useModelPlacement };
  placeModel();
  if (previous?.scale !== scale) view.app?.scheduleQualitySync();
}

window.setDesktopRotation = (rotation) => {
  if (desktopRotation === rotation) return;
  desktopRotation = rotation;
  view.app?.requestDesktopRotation();
};

function motionFades(model, metadata) {
  const manager = model.internalModel.motionManager;
  const sourceFades = view.session.catalog.motionFadePolicy === "source";
  const modern = Boolean(metadata.FileReferences);
  const motions = modern ? metadata.FileReferences.Motions : metadata.motions;
  manager.on("motionLoaded", (group, index, motion) => {
    const definition = motions?.[group]?.[index];
    // Cubism 3 uses seconds and Cubism 2 uses milliseconds in both the settings and the setter.
    if (modern) {
      motion.setFadeInTime?.(sourceFades ? (definition?.FadeInTime ?? 1) : 0);
      motion.setFadeOutTime?.(sourceFades ? (definition?.FadeOutTime ?? 1) : 0);
    } else {
      motion.setFadeIn?.(sourceFades ? (definition?.fade_in ?? 1000) : 0);
      motion.setFadeOut?.(sourceFades ? (definition?.fade_out ?? 1000) : 0);
    }
  });
}

async function loadCostumeAssets(session, costume, viewer, outfit) {
  const packed = await viewer?.prepare(costume.viewerKey ?? outfit);
  await loadEngine(!(packed?.modern ?? costume.cubism3));
  const file = asset(costume.file, modelBase(session));
  const role = Boolean(packed && costume.viewerKey && !costume.viewerActor);
  const raw = packed && !role ? packed.metadata : await data(file);
  const metadata = packed && !role ? packed.metadata : preview(raw, costume, file, session);
  if (role) {
    const other = packed.metadata.FileReferences || packed.metadata;
    const refs = metadata.FileReferences || metadata;
    const modern = packed.modern;
    const textures = modern ? "Textures" : "textures";
    refs[textures] = refs[textures].map(url => window.viewerInteraction.textureUrl(url, packed.textureAnisotropy));
    const motions = modern ? "Motions" : "motions";
    const expressions = modern ? "Expressions" : "expressions";
    const expressionFile = modern ? "File" : "file";
    const hits = modern ? "HitAreas" : "hit_areas";
    refs[motions] = {...other[motions], ...refs[motions]};
    const authored = other[expressions];
    const authoredFiles = new Set(authored.map(item => item[expressionFile]));
    refs[expressions] = [...authored, ...refs[expressions].filter(item => !authoredFiles.has(item[expressionFile]))];
    metadata[hits] = packed.metadata[hits];
    metadata.pageMouthIds = packed.metadata.pageMouthIds;
    if (modern) {
      const groups = Array.isArray(metadata.Groups) ? metadata.Groups : [];
      metadata.Groups = [
        ...groups.filter(group => group?.Target !== "Parameter" || !["EyeBlink", "LipSync"].includes(group.Name)),
        ...(packed.metadata.Groups ?? []),
      ];
    }
  }
  if (role || !packed) metadata.url = file;
  return { packed, raw, metadata };
}

const attachedViewerActors = new WeakMap();
const modelMotionLayers = new WeakMap();
const viewerSubmodels = new Map();
let viewerItemPress;
function viewerActor(model) {
  return attachedViewerActors.get(model);
}

function workbenchModel() {
  const key = view.costume?.viewerActor;
  return key ? viewerSubmodels.get(key)?.model : view.model;
}

function playPanelExpression(model, item) {
  if (!model) return;
  const actor = viewerActor(model);
  if (actor) {
    const file = asset(item.file, modelBase(view.session));
    const manager = model.internalModel.motionManager.expressionManager;
    const definition = manager?.definitions.find(entry => entry.file === file);
    if (definition) return actor.motion.expression({ expression: definition.name });
  }
  return model.expression(String(item.id));
}

function motionPlayer(model, packed) {
  let player = modelMotionLayers.get(model);
  if (!player) {
    const metadata = packed?.metadata;
    player = window.viewerRuntime.motionLayers(model, metadata?.FileReferences?.Motions ?? metadata?.motions ?? {});
    modelMotionLayers.set(model, player);
  }
  return player;
}

function attachViewerActor(model, packed, controllers) {
  if (!packed) return null;
  const actor = { packed, models: view.viewer, root: view.model };
  const play = (group, finalValues, execution) => {
    if (viewerActor(model) !== actor) return;
    const state = actor.parameters.state;
    const eventState = finalValues ? { ...state, readParameter: id => finalValues.get(id) ?? state.readParameter(id) } : state;
    return runViewerSteps(packed.dragMotion(group, eventState), model, eventState, undefined, false, execution).catch(reportViewerError);
  };
  actor.motion = motionPlayer(model, packed);
  actor.mesh = window.viewerRuntime.meshOverrides(model, packed.meshControllers);
  const variables = model === actor.root ? actor.models.variables : actor.models.variablesForChild(packed.key);
  actor.parameters = window.viewerParameters.attach(model,
    (group, values) => play(group, values, { manual: true }), variables, packed.parameterLoop,
    packed.mouseTracking,
    { ...packed.eyeBlink, blocked: actor.motion.authorsBlink, override: actor.motion.overrideMotionBlink },
    { ...packed.lipSyncProfile, blocked: actor.motion.authorsLipSync, override: actor.motion.overrideMotionLipSync },
    packed.naturalMovement, packed.valueControllers, packed.parameterOperands);
  actor.parameters.state.lipSync = packed.lipSyncEnabled;
  // Model-authored triggers can replace a pose retained by an earlier gesture at normal motion priority.
  window.viewerRuntime.triggers(model, packed, actor.parameters, controllers || packed.controllers,
    () => viewerActor(model) === actor && ownsPlayback(), group => play(group, undefined, { manual: true }));
  actor.motion.startStandby(packed.layerIdles, () => viewerActor(model) === actor && ownsPlayback(), play);
  attachedViewerActors.set(model, actor);
  const state = actor.parameters.state;
  actor.parameters.scheduleTicks(packed.tickEvents, () => viewerActor(model) === actor && ownsPlayback(),
    groups => runViewerSteps(packed.tickMotion(groups, state), model, state).catch(reportViewerError));
  model.internalModel.motionManager.once("destroy", () => {
    attachedViewerActors.delete(model);
    stopViewerSound(model);
  });
  return actor;
}

function positionViewerSubmodels() {
  if (!viewerSubmodels.size || !view.model) return;
  for (const { model, options } of viewerSubmodels.values()) {
    if (model) window.viewerRuntime.positionWorkshopChild(view.model, view.viewerCostume?.options, model, options);
  }
}

async function updateViewerSubmodel(action, owner) {
  const root = view.model;
  if (owner !== root) return false;
  const key = view.viewer?.resolveKey(action.key);
  if (!key) return;
  const old = viewerSubmodels.get(key);
  if (action.remove) {
    viewerSubmodels.delete(key);
    if (old?.model) {
      cancelViewerItem(old.model);
      view.app.stage.removeChild(old.model);
      old.model.destroy({ children: true });
    }
    return;
  }
  if (old || viewerSubmodels.size >= 6) return;
  const item = { position: action.position };
  viewerSubmodels.set(key, item);
  let model;
  try {
    const packed = await view.viewer.prepare(key);
    await loadEngine(!packed.modern);
    model = await PIXI.live2d.Live2DModel.from(packed.metadata, { autoInteract: false, motionPreload: "NONE" });
    if (view.model !== root || viewerSubmodels.get(key) !== item) {
      model.destroy({ children: true });
      return false;
    }
    item.model = model;
    item.options = packed.options;
    view.app.prepareModel(model, packed);
    const actor = attachViewerActor(model, packed);
    model.internalModel.on("beforeModelUpdate", () => moveMouth(model, packed.metadata.pageMouthIds ?? []));
    view.app.stage.addChild(model);
    const actors = [[0, root], ...[...viewerSubmodels.values()].filter(value => value.model)
      .map(value => [value.position, value.model])].sort(([left], [right]) => left - right);
    const offset = view.roleLayerDisplay ? 1 : 0;
    for (const [i, [, child]] of actors.entries()) view.app.stage.setChildIndex(child, i + offset);
    if (view.roleLayerDisplay) view.app.stage.setChildIndex(view.roleLayerDisplay.planes[1], view.app.stage.children.length - 1);
    positionViewerSubmodels();
    const costume = view.session.catalog.costumes.find(entry => entry.viewerActor === key);
    if (costume) {
      view.viewerOutfit = key;
      view.roleTouch = window.roleTouch.create(costume, packed);
      if (view.costume?.id !== costume.id) {
        view.costume = costume;
        closeViewerMenu();
        renderItems();
        if (!wallpaper && !wallpaperEditorPreset) send("costume", costume.id);
      }
      updateSceneTouchFrames();
    }
    await runViewerSteps(packed.startMotion(actor.parameters.state), model, actor.parameters.state);
  } catch (error) {
    if (viewerSubmodels.get(key) === item) viewerSubmodels.delete(key);
    if (model) {
      view.app.stage.removeChild(model);
      model.destroy({ children: true });
    }
    throw error;
  }
}

async function prepareRoleLayers(session, bounds) {
  const layers = session.roleLayers;
  if (!Array.isArray(layers) || !layers.length || !bounds.width || !bounds.height) return null;
  const planes = [new PIXI.Container(), new PIXI.Container()];
  const textures = new Map();
  const sprites = new Map();
  function loadTexture(path) {
    if (!textures.has(path)) {
      const image = new Image();
      image.src = asset(path, modelBase(session));
      textures.set(path, image.decode().then(() => PIXI.Texture.from(image)).catch(error => {
        console.warn("Role layer unavailable", path, error);
        return null;
      }));
    }
    return textures.get(path);
  }
  const images = await Promise.all(layers.map(layer => loadTexture(layer.asset)));
  layers.forEach((layer, index) => {
    const texture = images[index];
    if (!texture) return;
    const sprite = new PIXI.Sprite(texture);
    sprite.anchor.set(.5);
    sprite.position.set(bounds.x + bounds.width * layer.x, bounds.y + bounds.height * layer.y);
    sprite.scale.set(bounds.width * layer.width / texture.width);
    sprite.angle = layer.rotation;
    sprite.alpha = layer.opacity;
    sprite.visible = layer.visible;
    planes[layer.plane === "behind" ? 0 : 1].addChild(sprite);
    sprites.set(layer.id, sprite);
  });
  return {planes, sprites, textures: [...new Set(images.filter(Boolean))]};
}

function releaseRoleLayers(display) {
  if (display) for (const texture of display.textures) texture.destroy(true);
}

async function selectCostume(costume, present) {
  const ticket = beginPanelLoad();
  let ready = false;
  let boot;
  const generation = ++view.generation;
  $("#loading").hidden = false;
  try {
    const session = view.session;
    if (costume.spine) await loadEngine(false);
    const { packed, raw, metadata } = costume.spine ? {raw: {}, metadata: {}} :
      await loadCostumeAssets(session, costume, view.viewer, view.viewerOutfit);
    if (!view.app) view.app = makeRenderer();
    const next = costume.spine
      ? await window.spineWorkshop.open(asset("plain/viewer.json", modelBase(session)), "/pixi-spine.js", {
        play: action => playViewerSound(next, action),
        stop: channel => stopViewerSound(next, channel),
        mute: (channel, muted) => muteViewerSound(next, channel, muted),
        hideText: hideViewerCaption,
        caption: showViewerCaption, dialogue: showSpineMenu,
      }, () => view.model === next && ownsPlayback(), undefined, workshopVariableStorage(session, wallpaperEditorPreset))
      : await PIXI.live2d.Live2DModel.from(metadata, { autoInteract: false, motionPreload: "NONE" });
    const bounds = next.spineWorkshop?.bounds ?? next.getLocalBounds();
    const roleLayerDisplay = await prepareRoleLayers(session, bounds);
    if (generation !== view.generation) {
      next.destroy({ children: true });
      for (const plane of roleLayerDisplay?.planes || []) plane.destroy({children: true});
      releaseRoleLayers(roleLayerDisplay);
      return false;
    }
    const showModel = () => {
      if (generation !== view.generation) return false;
      view.app.prepareModel(next, packed);
      cancelViewerItem();
      const outgoing = view.app.stage.removeChildren();
      const outgoingLayers = view.roleLayerDisplay;
      view.roleLayerDisplay = roleLayerDisplay;
      viewerSubmodels.clear();
      view.model = next;
      view.viewerCostume = packed;
      const controllers = raw[raw.FileReferences ? "Controllers" : "controllers"];
      view.viewerParameters = costume.spine ? null : attachViewerActor(next, packed, packed?.controllers ?? controllers)?.parameters;
      // LuvPet renders the carrier's visible costume directly and owns the costume lifecycle.
      packed?.syncCostumeState(view.viewerParameters.state);
      native.setViewerShakeEnabled?.(Boolean(packed?.hasShake || next.spineWorkshop?.hasShake));
      closeViewerMenu();
      view.roleTouch = costume.spine ? null : window.roleTouch.create(costume, packed);
      if (costume.viewerKey) view.viewerOutfit = costume.viewerActor ?? costume.viewerKey;
      view.visibleFit = null;
      view.costume = costume;
      view.bounds = bounds;
      const targets = metadata.pageMouthIds ?? [];
      if (!costume.spine) {
        next.internalModel.on("beforeModelUpdate", () => moveMouth(next, targets));
        if (!packed) motionFades(next, metadata);
      }
      view.app.stage.addChild(next);
      if (roleLayerDisplay) {
        view.app.stage.addChildAt(roleLayerDisplay.planes[0], 0);
        view.app.stage.addChild(roleLayerDisplay.planes[1]);
      }
      placeModel();
      view.app.renderer.render(view.app.stage);
      for (const model of outgoing) model.destroy({ children: true });
      releaseRoleLayers(outgoingLayers);
      $("#loading").hidden = !costume.viewerActor;
      updateSceneTouchFrames();
      if (packed) {
        const state = view.viewerParameters.state;
        if (costume.viewerCostumeNumber) state.variables.set("selected_costume", costume.viewerCostumeNumber);
        boot = runViewerSteps(packed.startMotion(state), next, state).catch(reportViewerError);
        startViewerIdle();
      }
      if (next.spineWorkshop) {
        next.once("destroyed", () => stopViewerSound(next));
        next.spineWorkshop.start();
      }
      window.spineWorkshop.showAppearanceControls($("#spine-appearance"), next.spineWorkshop, viewerActor(next));
      renderItems();
      updateWallpaperButton();
      scheduleWallpaperFrame();
      ready = true;
      return true;
    };
    if (present) await present(showModel);
    else if (view.model) await transitionPanel(showModel);
    else showModel();
    if (!ready) {
      next.destroy({ children: true });
      for (const plane of roleLayerDisplay?.planes || []) plane.destroy({children: true});
      releaseRoleLayers(roleLayerDisplay);
    }
    if (ready && costume.viewerActor) {
      await boot;
      ready = generation === view.generation && workbenchModel() === viewerSubmodels.get(costume.viewerActor)?.model && Boolean(workbenchModel());
      if (ready) scheduleWallpaperFrame();
    }
    return ready;
  } finally {
    if (generation === view.generation) {
      $("#loading").hidden = true;
      if (ready) revealPanelGestureShortcut();
      native.reportModelRendering?.(ready ? "ready" : "error");
      finishPanelLoad(ticket, ready);
    }
  }
}

function items(kind) {
  const catalog = view.session?.catalog;
  if (!catalog) return [];
  if (kind === "costume") return catalog.costumes;
  if (kind === "voice") return (catalog.voices || []).filter(item => !item.performanceOnly &&
    (!item.costumeIds || item.costumeIds.includes(view.costume?.id)));
  if (kind === "expression") return view.costume?.expressions || [];
  return view.costume?.actions || [];
}

function button(text, className, click) {
  const node = document.createElement("button");
  node.className = className;
  node.textContent = text;
  node.addEventListener("click", click);
  return node;
}

function renderItems() {
  if (!view.session || view.session.limited || pet) return;
  const query = $("#filter").value.trim().toLocaleLowerCase();
  const entries = items(view.tab).filter((item) =>
    (!showFavorites || isFavorite(item, favoriteIds)) &&
    (item.name || "").toLocaleLowerCase().includes(query));
  const list = document.createDocumentFragment();
  for (const item of entries) {
    const row = document.createElement("li");
    const play = button(item.name, "item", () => send(view.tab, item.id));
    if (view.tab === "costume") play.setAttribute("aria-pressed", String(view.costume?.id === item.id));
    row.append(play);
    if (item.flag) {
      const saved = isFavorite(item, favoriteIds);
      const heart = button(saved ? "♥" : "♡", "heart", () => {
        if (saved) {
          favoriteIds.delete(item.flag);
          for (const alias of item.aliasFlags || []) favoriteIds.delete(alias);
        } else favoriteIds.add(item.flag);
        writeDesktopSetting("favorites:" + view.session.catalog.id, [...favoriteIds]);
        renderItems();
      });
      heart.setAttribute("aria-label", saved ? "取消收藏" : "收藏");
      row.append(heart);
    }
    list.append(row);
  }
  const container = $("#items");
  container.textContent = "";
  container.append(list);
  $("#empty").hidden = Boolean(entries.length);
  updateLoops();
}

function setTab(tab, animate = false) {
  view.tab = tab;
  $("#filter").value = "";
  $("#filter").placeholder = "搜索" + names[tab];
  document.querySelectorAll("[data-tab]").forEach((node) =>
    node.setAttribute("aria-pressed", String(node.dataset.tab === tab)));
  $("#favorites").setAttribute("aria-pressed", String(showFavorites));
  $("#favorites").textContent = showFavorites ? "♥" : "♡";
  renderItems();
  if (animate) rewindRoleList();
  if (animate && !matchMedia("(prefers-reduced-motion: reduce)").matches) {
    for (const element of [$("#items"), $("#empty")]) {
      element.getAnimations().forEach(animation => animation.cancel());
      if (!element.hidden) element.animate([{opacity: .45, translate: "0 3px"}, {opacity: 1, translate: "0 0"}],
        {duration: 150, easing: "ease-out"});
    }
  }
}

window.voiceImported = async () => {
  try {
    const session = await data("/session");
    if (session && view.session?.version === session.version) {
      openPerformance.voiceImported(session);
      view.session.catalog.voices = session.catalog.voices;
      window.showAppNotice("语音已导入");
    }
  } catch (error) { window.showAppNotice(error.message); }
};

function rewindRoleList() {
  $("#role-list").scrollTop = 0;
}

function readFavoriteIds() {
  return new Set(JSON.parse(readDesktopSetting("favorites:" + view.session.catalog.id) || "[]"));
}

function isFavorite(item, favorites) {
  return favorites.has(item.flag) || item.aliasFlags?.some(flag => favorites.has(flag));
}

function readDesktopSetting(key) {
  const shared = native.desktopSetting(key);
  if (shared !== null || wallpaper) return shared;
  const legacy = localStorage.getItem(key);
  if (legacy !== null && !pet && !wallpaper && key !== "wallpaper-scene-v1") native.setDesktopSetting(key, legacy);
  return legacy;
}

function writeDesktopSetting(key, data) {
  const value = JSON.stringify(data);
  if (!native.setDesktopSetting(key, value)) throw new Error("无法保存桌面设置，请检查可用存储空间。");
}

function updateLoops() {
  $("#loop").setAttribute("aria-pressed", String(loops.has(view.tab)));
  document.querySelectorAll("[data-loop]").forEach((node) =>
    node.setAttribute("aria-pressed", String(loops.has(node.dataset.loop))));
  if (viewerMenuPage) renderViewerMenu();
}

function send(type, id = 0, kind = "", loop) {
  if (!view.session || view.session.limited) return;
  const outfit = type === "action" || type === "expression" ? view.costume?.id : undefined;
  const command = { type, id, kind, role: view.session.catalog.id, outfit, loop };
  if (wallpaper || wallpaperEditorPreset) receiveCommand(command, true);
  else native.command(JSON.stringify(command));
}

function ownsPlayback() {
  if (pet) return overlayVisible;
  if (wallpaper) return wallpaperPlaybackActive;
  return panelPlaybackActive && !wallpaperPanelReloading && !viewingSavedWallpaper() && !document.hidden && !overlayVisible;
}

function viewingSavedWallpaper() {
  return Boolean(wallpaperEditorPreset || window.sceneLayers?.savedPreviewOpen);
}

function updateLoopOwner() {
  if (!ownsPlayback()) stopVoice();
  playback.arm();
}

window.setPlaybackActive = (active) => {
  if (wallpaper) wallpaperPlaybackActive = active;
  else {
    panelPlaybackActive = active;
    if (!pet) {
      if (active) view.app?.resume();
      else view.app?.pause();
      window.sceneLayers?.setVisible(active && !document.hidden);
    }
  }
  updateLoopOwner();
};
if (!pet && !wallpaper) document.addEventListener("visibilitychange", updateLoopOwner);

function sendLoopStep(track, type, id, kind = "") {
  playback.dispatch(track, (step) => send(type, id, kind, step));
}

function runDueLoop(kind, now) {
  const catalog = view.session.catalog;
  const costume = view.costume;
  if (kind === "action") {
    const data = readPerformances(catalog.id);
    if (data.enabled) {
      const next = nextPerformance(data);
      if (!next) return playback.schedule(kind, loopIntervals.expression);
      if (next.group.tracks.voice && voiceEndsAt > now) return playback.schedule(kind, voiceEndsAt - now + 200);
      performanceCursor.set(next.cursor, next.group.id);
      sendLoopStep(kind, "performance", costume.id, next.group.id);
      return;
    }
  }
  if (kind === "voice" && voiceEndsAt > now) return playback.schedule(kind, voiceEndsAt - now + 200);
  const choices = kind === "costume" ? catalog.costumes.filter((item) => item.id !== costume.id)
    : performanceChoices(catalog, costume, false)[kind];
  const item = choices[Math.floor(Math.random() * choices.length)];
  if (item) sendLoopStep(kind, kind, item.id);
  else playback.schedule(kind);
}

function playRandom(kind, filter = () => true) {
  const list = items(kind).filter(filter);
  if (!list.length) return false;
  const choices = kind === "costume" && list.length > 1 ? list.filter((item) => item.id !== view.costume?.id) : list;
  send(kind, choices[Math.floor(Math.random() * choices.length)].id);
  return true;
}

function playInteraction(kind, filter = () => true) {
  const favorites = native.interactionFavoritesOnly() ? readFavoriteIds() : null;
  const played = playRandom(kind, (item) => filter(item) && (!favorites || (
    isFavorite(item, favorites) && (kind !== "costume" || item.id !== view.costume?.id)
  )));
  if (!played && favorites) {
    const detail = kind === "costume" ? "请先收藏另一套衣装" : `这个部位暂无已收藏的${names[kind]}`;
    window.showAppNotice(`已开启「互动收藏」，${detail}`);
  }
}

function enableCaptionDrag(card, bounds, report = () => {}) {
  let position;
  let drag;
  const clamp = (point, size, extent) => {
    const inset = Math.min(size, extent) / 2;
    return Math.max(inset, Math.min(extent - inset, point));
  };

  function layout() {
    if (!card.hidden && (position || pet)) {
      const area = bounds();
      if (area.width && area.height) {
        card.style.maxWidth = area.width * .94 + "px";
        const x = clamp((position?.x ?? .5) * area.width, card.offsetWidth, area.width);
        const y = clamp((position?.y ?? .94) * area.height, card.offsetHeight, area.height);
        card.style.left = (area.x + x) + "px";
        card.style.top = (area.y + y) + "px";
        card.style.bottom = "auto";
        card.style.transform = "translate(-50%, -50%)";
      }
    }
    report(card.hidden ? null : card.getBoundingClientRect());
  }

  card.addEventListener("pointerdown", (event) => {
    if (!event.isPrimary || event.button !== 0 || drag) return;
    const rect = card.getBoundingClientRect();
    drag = { id: event.pointerId, x: event.clientX - rect.left - rect.width / 2,
      y: event.clientY - rect.top - rect.height / 2 };
    card.setPointerCapture(event.pointerId);
    event.preventDefault();
  });
  card.addEventListener("pointermove", (event) => {
    if (drag?.id !== event.pointerId || card.hidden) return;
    const parent = card.offsetParent.getBoundingClientRect();
    const area = bounds();
    if (!area.width || !area.height) return;
    const x = event.clientX - parent.left - card.offsetParent.clientLeft - drag.x - area.x;
    const y = event.clientY - parent.top - card.offsetParent.clientTop - drag.y - area.y;
    position = { x: clamp(x, card.offsetWidth, area.width) / area.width,
      y: clamp(y, card.offsetHeight, area.height) / area.height };
    layout();
  });
  for (const type of ["pointerup", "pointercancel", "lostpointercapture"]) {
    card.addEventListener(type, (event) => {
      if (drag?.id === event.pointerId) drag = null;
    });
  }
  new ResizeObserver(layout).observe(card.parentElement);
  return { layout, get dragging() { return Boolean(drag) && !card.hidden; } };
}

function stopVoice() {
  clearTimeout(viewerCaptionTimer);
  viewerCaptionTimer = undefined;
  ++voiceGeneration;
  for (const model of viewerSounds.keys()) stopViewerSound(model);
  voiceEndsAt = 0;
  if (audioNode) {
    try { audioNode.stop(); } catch {}
    audioNode = null;
  }
  viewerVoice = false;
  caption.hidden = true;
  captionDrag.layout();
  mouth = 0;
}

window.setCaptionCardsEnabled = (enabled) => {
  captionCardsEnabled = enabled;
  for (const toggle of captionToggles) toggle.checked = enabled;
  caption.hidden = !enabled || (!audioNode && viewerCaptionTimer === undefined) || !caption.textContent;
  captionDrag.layout();
};

function voiceContext() {
  if (!audioContext) audioContext = new AudioContext();
  if (!analyser) {
    analyser = audioContext.createAnalyser();
    analyser.fftSize = 256;
    samples = new Uint8Array(analyser.fftSize);
    voiceGain = audioContext.createGain();
    analyser.connect(voiceGain).connect(audioContext.destination);
  }
}

async function playVoice(item) {
  stopVoice();
  const generation = voiceGeneration;
  voiceContext();
  const url = item.url ?? asset(item.file);
  await audioContext.resume();
  const response = await fetch(url);
  if (!response.ok) throw new Error("语音资源读取失败");
  const buffer = await audioContext.decodeAudioData(await response.arrayBuffer());
  if (generation !== voiceGeneration) return;
  const node = audioContext.createBufferSource();
  audioNode = node;
  voiceGain.gain.value = 1;
  node.buffer = buffer;
  node.connect(analyser);
  caption.textContent = item.performanceOnly ? item.caption || "" : item.caption || item.name;
  window.setCaptionCardsEnabled(native.captionCardsEnabled());
  node.onended = () => {
    if (audioNode !== node) return;
    stopVoice();
  };
  node.start();
  const duration = buffer.duration * 1000;
  voiceEndsAt = performance.now() + duration;
  return duration;
}

function stopViewerSound(model, channel) {
  const sounds = viewerSounds.get(model);
  if (!sounds) return;
  for (const [number, sound] of sounds) {
    if (channel !== undefined && channel !== number) continue;
    sounds.delete(number);
    clearTimeout(sound.captionTimer);
    if (sound.node) {
      sound.node.onended = null;
      try { sound.node.stop(); } catch {}
      sound.node.disconnect();
      sound.gain.disconnect();
      sound.analyser?.disconnect();
      if (audioNode === sound.node) {
        audioNode = null;
        viewerVoice = false;
        voiceEndsAt = 0;
      }
    }
  }
  if (!sounds.size) viewerSounds.delete(model);
}

function muteViewerSound(model, channel = 0, muted) {
  let channels = mutedViewerChannels.get(model);
  if (muted) {
    if (!channels) mutedViewerChannels.set(model, channels = new Set());
    channels.add(channel);
  } else channels?.delete(channel);
  const playing = viewerSounds.get(model)?.get(channel);
  if (playing?.gain) playing.gain.gain.value = muted ? 0 : playing.volume;
}

async function playViewerSound(model, action) {
  const actor = viewerActor(model);
  const channel = action.channel ?? 0;
  const captionRevision = viewerCaptionRevision;
  const requestedAt = performance.now();
  stopViewerSound(model, channel);
  const sounds = viewerSounds.get(model) ?? new Map();
  const sound = { volume: action.soundVolume ?? 1 };
  sounds.set(channel, sound);
  viewerSounds.set(model, sounds);
  voiceContext();
  try {
    await audioContext.resume();
    const response = await fetch(action.sound);
    if (!response.ok) throw new Error("语音资源读取失败");
    const buffer = await audioContext.decodeAudioData(await response.arrayBuffer());
    if (viewerActor(model) !== actor || sounds.get(channel) !== sound) return 0;
    const node = sound.node = audioContext.createBufferSource();
    const gain = sound.gain = audioContext.createGain();
    node.buffer = buffer;
    node.loop = Boolean(action.soundLoop);
    gain.gain.value = mutedViewerChannels.get(model)?.has(channel) ? 0 : sound.volume;
    node.connect(gain);
    if (channel === 0 && model === view.model) gain.connect(analyser);
    else if (channel === 0) {
      sound.analyser = audioContext.createAnalyser();
      sound.analyser.fftSize = 256;
      sound.samples = new Uint8Array(sound.analyser.fftSize);
      gain.connect(sound.analyser).connect(audioContext.destination);
    } else gain.connect(audioContext.destination);
    const elapsed = performance.now() - requestedAt;
    const delay = Math.max(0, (action.soundDelay ?? 0) - elapsed);
    if (channel === 0 && model === view.model) {
      if (audioNode && !viewerVoice) {
        audioNode.onended = null;
        audioNode.stop();
      }
      audioNode = node;
      viewerVoice = true;
      voiceGain.gain.value = 1;
      voiceEndsAt = action.soundLoop ? Infinity : performance.now() + delay + buffer.duration * 1000;
    }
    if (action.text) sound.captionTimer = setTimeout(() => {
      if (sounds.get(channel) === sound && captionRevision === viewerCaptionRevision) {
        showViewerCaption(action.text, action.textDuration);
      }
    }, Math.max(0, (action.textDelay ?? action.soundDelay ?? 0) - elapsed));
    node.onended = () => { if (sounds.get(channel) === sound) stopViewerSound(model, channel); };
    node.start(audioContext.currentTime + delay / 1000);
    return action.soundLoop ? 0 : buffer.duration * 1000 + delay;
  } catch (error) {
    if (sounds.get(channel) === sound) stopViewerSound(model, channel);
    throw error;
  }
}

function moveMouth(model, ids) {
  const actor = viewerActor(model);
  if (!ids.length) return;
  const primary = model === view.model;
  const childSound = primary ? undefined : viewerSounds.get(model)?.get(0);
  if (primary ? !audioNode : !childSound?.analyser) {
    actor?.parameters.applyLipSync();
    return;
  }
  const audioSamples = primary ? samples : childSound.samples;
  (primary ? analyser : childSound.analyser).getByteTimeDomainData(audioSamples);
  if (actor) { actor.parameters.applyLipSync(audioSamples); return; }
  const rms = Math.sqrt(audioSamples.reduce((sum, value) => sum + ((value - 128) / 128) ** 2, 0) / audioSamples.length);
  mouth += (Math.min(1, rms * 4.2) - mouth) * .44;
  window.viewerRuntime.applyMouth(model.internalModel.coreModel, ids, mouth, true);
}

function resetModelExpression(model = workbenchModel()) {
  window.viewerRuntime.clearExpression(model);
}

function resetActivePlayback() {
  pendingAction = undefined;
  for (const [layer, request] of panelActionRuns) {
    if (layer !== 0 || request.model !== view.model) viewerActor(request.model)?.motion.stop(layer);
  }
  panelActionRuns.clear();
  stopVoice();
  const player = modelMotionLayers.get(view.model);
  player?.clearPoses();
  player?.clearLayerExpressions();
  for (const child of viewerSubmodels.values()) viewerActor(child.model)?.motion.clearLayerExpressions();
  if (player) player.stop(0);
  else view.model?.internalModel?.motionManager.stopAllMotions();
  resetModelExpression();
}

function cancelPlayback() {
  playback.reset();
  resetActivePlayback();
  updateLoops();
}

function readPerformances(role) {
  try {
    const stored = wallpaperEditorPreset ? wallpaperEditorPreset.settings?.["performances:" + role] :
      native.performanceSettings(view.session.version, role);
    const data = JSON.parse(stored);
    if (data && typeof data.enabled === "boolean" && data.groups && typeof data.groups === "object") {
      mergeOutfitPerformances(data.groups, view.session?.catalog.costumes || []);
      return data;
    }
  } catch {}
  return { enabled: false, groups: {} };
}

function writePerformances(model, update) {
  if (view.session?.version !== model || wallpaperEditorPreset) throw new Error("模型已切换，请重新打开演出设置。");
  const data = readPerformances(view.session.catalog.id);
  update(data);
  if (!native.savePerformanceSettings(model, JSON.stringify(data))) {
    throw new Error("无法保存演出配置，请检查模型和可用存储空间。");
  }
}

function setPerformanceEnabled(model, enabled) {
  writePerformances(model, (data) => { data.enabled = enabled; });
}

function nextPerformance(data) {
  const { costume } = view;
  if (!costume) return;
  const groups = outfitPerformances(data.groups[costume.flag]);
  if (!groups.length) return;
  const cursor = view.session.version + ":" + costume.flag;
  const last = performanceCursor.get(cursor) || data.last?.[costume.flag];
  return { cursor, group: groups[(groups.findIndex((group) => group.id === last) + 1) % groups.length] };
}

function sendPerformance(data) {
  const next = nextPerformance(data);
  if (!next) return;
  performanceCursor.set(next.cursor, next.group.id);
  send("performance", view.costume.id, next.group.id);
}

function actionLoopDelay(item) {
  return Math.max(600, (item.duration || 1) * 1000 + 600);
}

async function playPanelAction(model, item, automatic = false) {
  if (!model || (automatic && pendingAction && !pendingAction.automatic)) return false;
  const actor = viewerActor(model);
  const state = actor?.parameters.state;
  const steps = actor?.packed.panelAction(item.file, state);
  if (steps === null) return false;
  const track = steps?.find(step => step.motion);
  const layer = track?.layer ?? 0;
  const request = { model, automatic, started: false };
  pendingAction = request;
  panelActionRuns.delete(layer);
  const player = motionPlayer(model);
  const action = track ?? { motion: "page_" + item.id, priority: 9 };
  const entry = actor?.packed.panelStart(item.file);
  const current = () => workbenchModel() === model && !playback.costumeChange &&
    (request.started ? panelActionRuns.get(layer) === request : pendingAction === request);
  try {
    const [motion, startingPose] = await Promise.all([player.load(action), entry?.pose && player.load(entry.pose)]);
    if (!motion || !current()) return false;
    const execution = { current, silent: true, manual: true, holdEnd: true };
    if (entry && (!entry.pose || startingPose)) {
      let prepared = false;
      execution.startingState = (candidate) => {
        if (prepared || candidate.motion !== action.motion || (candidate.layer ?? 0) !== layer) return;
        prepared = true;
        return { pose: startingPose, apply() {
          for (const [name, value] of entry.values) {
            if (name.startsWith("@")) actor.parameters.prepareParameter(name.slice(1), value);
            else state.variables.set(name, value);
          }
        } };
      };
    }
    if (track) {
      panelActionRuns.set(layer, request);
      let signalStart;
      const started = new Promise(resolve => { signalStart = resolve; });
      execution.onMotionStart = (candidate) => {
        if (candidate.motion === track.motion && (candidate.layer ?? 0) === layer && !request.started) {
          request.started = true;
          signalStart(true);
        }
      };
      const finished = runViewerSteps(steps, model, state, undefined, true, execution).catch(error => {
        if (current()) reportViewerError(error);
        return false;
      }).finally(() => {
        if (panelActionRuns.get(layer) === request) panelActionRuns.delete(layer);
      });
      return await Promise.race([started, finished]);
    }
    return await player.play(action, execution);
  } catch (error) {
    if (pendingAction === request && workbenchModel() === model) throw error;
    return false;
  } finally {
    if (pendingAction === request) pendingAction = undefined;
  }
}

async function playPerformance(outfit, presetId, sound, automatic) {
  const { costume, session } = view;
  const model = workbenchModel();
  if (session.limited || costume?.id !== outfit || !model || !$("#loading").hidden) return;
  const { enabled, groups } = readPerformances(session.catalog.id);
  const group = outfitPerformances(groups[costume.flag]).find((item) => item.id === presetId);
  if (!enabled || !group) return;
  const choices = performanceChoices(session.catalog, costume, true, wallpaper || Boolean(wallpaperEditorPreset));
  const tracks = {};
  for (const kind of performanceTracks) {
    if (!group.tracks[kind]) continue;
    const item = choices[kind].find((entry) => matchesItemFlag(entry, group.tracks[kind]));
    if (!item) return;
    tracks[kind] = item;
  }
  if (!Object.keys(tracks).length) return;
  if (!automatic) resetActivePlayback();
  if (tracks.expression && !tracks.expression.file) resetModelExpression();
  const [, , voiceDuration] = await Promise.all([
    tracks.action && playPanelAction(model, tracks.action, automatic),
    tracks.expression?.file && playPanelExpression(model, tracks.expression),
    tracks.voice && sound && playVoice(tracks.voice),
  ]);
  return Math.max(tracks.action ? actionLoopDelay(tracks.action) : 0,
    voiceDuration ? voiceDuration + 600 : 0,
    tracks.action || tracks.voice ? loopIntervals.action : loopIntervals.expression);
}

function changePlaybackCostume(item, session) {
  return playback.changeCostume(async () => {
    if (view.session !== session || view.costume?.id === item.id) return;
    stopVoice();
    try {
      await selectCostume(item);
    } finally {
      if (view.session === session && view.costume?.id !== item.id) {
        view.viewerCostume?.syncCostumeState(view.viewerParameters.state);
      }
    }
  });
}

async function receiveCommand(command, sound) {
  if (!view.session || view.session.catalog.id !== command.role || (viewingSavedWallpaper() && command.type !== "loop")) return;
  const session = view.session;
  const generation = playback.generation;
  const { type, id, kind, outfit, loop } = command;
  if (!playback.accepts(loop)) return;
  let delay;
  try {
    if (type === "reset") return cancelPlayback();
    if (type === "loop" && Object.hasOwn(loopIntervals, kind)) {
      playback.toggle(kind, Boolean(id));
      return updateLoops();
    }
    if (type === "costume") {
      const item = items(type).find((entry) => entry.id === id);
      if (!item) return;
      delay = loopIntervals.costume;
      await changePlaybackCostume(item, session);
      return;
    }
    while (playback.costumeChange) await playback.costumeChange.catch(() => {});
    if (view.session !== session || generation !== playback.generation || !view.costume ||
        (outfit !== undefined && outfit !== view.costume.id)) return;
    if (type === "performance") {
      const interval = await playPerformance(id, kind, sound, Boolean(loop));
      if (loop) delay = interval;
      return;
    }
    const item = (loop && type === "voice" ? performanceChoices(session.catalog, view.costume, false).voice
      : items(type)).find((entry) => entry.id === id);
    if (!item) return;
    if (type === "action") {
      if (await playPanelAction(workbenchModel(), item, Boolean(loop))) delay = actionLoopDelay(item);
    } else if (type === "expression") {
      delay = loopIntervals.expression;
      if (item.file) await playPanelExpression(workbenchModel(), item);
      else resetModelExpression();
    } else if (type === "voice") {
      delay = loopIntervals.voice;
      if (sound) delay += (await playVoice(item)) ?? 0;
    }
  } catch (error) {
    native.reportRuntimeFailure?.(type);
    reportError(error.message);
    console.error(error);
  } finally {
    playback.complete(loop, type, delay, generation === playback.generation && view.session === session);
  }
}

function reportPetBounds(name, rect) {
  const bounds = rect && innerWidth && innerHeight
    ? [rect.left / innerWidth, rect.top / innerHeight, rect.right / innerWidth, rect.bottom / innerHeight]
    : [0, 0, 0, 0];
  const key = bounds.join(",");
  if (reportedControls.get(name) === key) return;
  reportedControls.set(name, key);
  native.controlBounds(name, ...bounds);
}

function desktopControlArea() {
  const width = pet ? $("#canvas").clientWidth * desktopModelScale : captionStage.clientWidth;
  const height = pet ? $("#canvas").clientHeight * desktopModelScale : captionStage.clientHeight;
  if (!pet || !desktopCrop) return { x: 0, y: 0, width, height };
  const [left, top, right, bottom] = desktopCrop;
  return { x: left * width, y: top * height, width: (right - left) * width, height: (bottom - top) * height };
}

function setDesktopScale(scale) {
  desktopModelScale = scale;
  $("#canvas").style.transform = `scale(${desktopModelScale})`;
  if (!desktopMoving) {
    desktopRasterScale = desktopModelScale;
    captionDrag.layout();
    updateThirdPartyMenuButton();
  }
}
window.setDesktopScale = setDesktopScale;

window.setDesktopCrop = (...bounds) => {
  desktopCrop = bounds;
  captionDrag.layout();
  updateThirdPartyMenuButton();
};

function positionPetMenu() {
  if (!viewerMenuElement.hidden) {
    positionViewerMenu();
    return;
  }
  if (petMenu.hidden) return;
  const area = pet || wallpaper ? desktopControlArea() : { x: 0, y: 0, width: innerWidth, height: innerHeight };
  petMenu.style.maxWidth = Math.max(0, area.width - 8) + "px";
  petMenu.style.maxHeight = Math.max(0, area.height - 8) + "px";
  const right = area.x + area.width - petMenu.offsetWidth - 4;
  const top = area.y + (area.height - petMenu.offsetHeight) / 2;
  petMenu.style.top = Math.max(area.y + 4, top) + "px";
  petMenu.style.left = Math.max(area.x + 4, right) + "px";
  if (pet) reportPetBounds("menu", petMenu.getBoundingClientRect());
}

function showPetMenu(show = petMenu.hidden) {
  if (show) closeViewerMenu();
  petMenu.hidden = !show;
  if (show) {
    petMenu.scrollTop = 0;
    updateThirdPartyMenuButton();
  } else {
    if (pet) reportPetBounds("menu", null);
    updateThirdPartyMenuButton();
    scheduleWallpaperFrame();
  }
}

function reportShortcutMenuBounds() {
  if (!pet) return;
  const visible = !petMenuButton.hidden && getComputedStyle(petMenuButton).visibility === "visible";
  reportPetBounds("menuButton", visible ? petMenuButton.getBoundingClientRect() : null);
}

function hideShortcutMenuButton() {
  clearTimeout(shortcutMenuTimer);
  petMenuButton.classList.remove("is-visible");
  petMenuButton.inert = true;
  reportShortcutMenuBounds();
}

function revealShortcutMenuButton() {
  petMenuButton.classList.add("is-visible");
  petMenuButton.inert = false;
  clearTimeout(shortcutMenuTimer);
  shortcutMenuTimer = setTimeout(hideShortcutMenuButton, shortcutIdleTime);
  reportShortcutMenuBounds();
}

function revealWallpaperMenuOnTap(x, y) {
  if (!wallpaper || petMenuButton.hidden) return;
  const bounds = petMenuButton.getBoundingClientRect();
  const hitSlop = 10;
  if (x >= bounds.left - hitSlop && x <= bounds.right + hitSlop
      && y >= bounds.top - hitSlop && y <= bounds.bottom + hitSlop) revealShortcutMenuButton();
}

function updateThirdPartyMenuButton() {
  const panel = !pet && !wallpaper;
  const root = document.documentElement.classList;
  const panelAcceptsMenu = !viewingSavedWallpaper() && (!root.contains("scene-edit") || root.contains("scene-preview"));
  const visible = (!panel || panelAcceptsMenu) && view.model && usesThirdPartyMenu() && thirdPartyMenuEnabled
    && petMenu.hidden && viewerMenuElement.hidden && (!wallpaper || wallpaperVisible) && (!pet || overlayVisible);
  const wasHidden = petMenuButton.hidden;
  petMenuButton.hidden = !visible;
  if (visible && pet) {
    const area = desktopControlArea();
    petMenuButton.style.left = Math.max(area.x + 18, area.x + area.width - 21) + "px";
    petMenuButton.style.top = area.y + area.height / 2 + "px";
  }
  if (pet || wallpaper) {
    if (!visible) hideShortcutMenuButton();
    else if (wasHidden) revealShortcutMenuButton();
    else reportShortcutMenuBounds();
  }
  positionPetMenu();
}

function renderViewerMenu() {
  viewerMenuBounds = window.viewerMenu.render(viewerMenuElement, viewerMenuPage, loops, activateViewerMenu, closeViewerMenu);
  positionViewerMenu();
}

function openViewerMenu(page, model = workbenchModel(), anchor) {
  if (!nativeMenuEnabled) return;
  if (page === viewerMenuPage) return closeViewerMenu();
  if (!petMenu.hidden) showPetMenu(false);
  viewerMenuPage = page;
  viewerMenuModel = model;
  viewerMenuAnchor = anchor;
  viewerMenuElement.hidden = false;
  renderViewerMenu();
  updateThirdPartyMenuButton();
  scheduleWallpaperFrame();
}

function closeViewerMenu() {
  if (viewerMenuElement.hidden) return;
  viewerMenuPage = viewerMenuBounds = null;
  viewerMenuModel = null;
  viewerMenuAnchor = null;
  viewerMenuElement.hidden = true;
  viewerMenuElement.replaceChildren();
  if (pet) reportPetBounds("menu", null);
  if (pet || wallpaper) updateThirdPartyMenuButton();
  scheduleWallpaperFrame();
}

function showSpineMenu(page, choose) {
  page.choose = choose;
  openViewerMenu(page);
  return () => { if (viewerMenuPage === page) closeViewerMenu(); };
}

function positionViewerMenu() {
  if (viewerMenuElement.hidden || !view.model) return;
  let area = pet || wallpaper ? desktopControlArea() : { x: 0, y: 0, width: innerWidth, height: innerHeight };
  if (!viewerMenuBounds && !pet && !wallpaper && !document.documentElement.classList.contains("immersive-preview")) {
    const stage = $("#stage").getBoundingClientRect();
    const top = Math.max(stage.top, $("#toolbar").getBoundingClientRect().bottom);
    const bottom = Math.min(stage.bottom, innerHeight);
    if (bottom - top >= 160) area = { x: stage.left, y: top, width: stage.width, height: bottom - top };
  }
  const maxWidth = Math.max(0, area.width - 8);
  const maxHeight = Math.max(0, Math.min(area.height - 8, viewerMenuBounds ? area.height : innerHeight * .72));
  let centerX = area.x + area.width / 2;
  let centerY = area.y + area.height / 2;
  viewerMenuElement.style.maxWidth = maxWidth + "px";
  viewerMenuElement.style.maxHeight = maxHeight + "px";
  if (viewerMenuBounds) {
    const { box, normalized } = viewerMenuBounds;
    const model = viewerMenuModel ?? view.model;
    const { app } = view;
    const { internalModel, worldTransform } = model;
    const rect = $("#canvas").getBoundingClientRect();
    const [left, top, right, bottom] = box;
    const project = (x, y) => {
      const point = new PIXI.Point(normalized ? x * internalModel.pixelsPerUnit + internalModel.originalWidth / 2 : x,
        normalized ? y * internalModel.pixelsPerUnit + internalModel.originalHeight / 2 : y);
      internalModel.localTransform.apply(point, point);
      worldTransform.apply(point, point);
      return [rect.left + point.x * rect.width / app.screen.width, rect.top + point.y * rect.height / app.screen.height];
    };
    const a = project(left, top), b = project(right, top);
    [centerX, centerY] = project((left + right) / 2, (top + bottom) / 2);
    const aspect = (bottom - top) / (right - left);
    const width = Math.min(maxWidth, maxHeight / aspect, Math.max(116, Math.hypot(b[0] - a[0], b[1] - a[1])));
    viewerMenuElement.style.width = width + "px";
    viewerMenuElement.style.height = width * aspect + "px";
  } else {
    viewerMenuElement.style.width = "";
    viewerMenuElement.style.height = "";
  }
  if (viewerMenuAnchor && !viewerMenuBounds) {
    const { x, y } = window.viewerMenu.beside(viewerMenuAnchor,
      viewerMenuElement.offsetWidth, viewerMenuElement.offsetHeight, area);
    centerX = x + viewerMenuElement.offsetWidth / 2;
    centerY = y + viewerMenuElement.offsetHeight / 2;
  }
  viewerMenuElement.style.left = Math.max(area.x + 4,
    Math.min(centerX - viewerMenuElement.offsetWidth / 2, area.x + area.width - viewerMenuElement.offsetWidth - 4)) + "px";
  viewerMenuElement.style.top = Math.max(area.y + 4,
    Math.min(centerY - viewerMenuElement.offsetHeight / 2, area.y + area.height - viewerMenuElement.offsetHeight - 4)) + "px";
  if (pet) reportPetBounds("menu", viewerMenuElement.getBoundingClientRect());
}

function activateViewerMenu(button) {
  if (!viewerMenuPage) return;
  if (viewerMenuPage.choose) {
    viewerMenuPage.choose(button.group);
    return;
  }
  const model = viewerMenuModel ?? view.model;
  const actor = viewerActor(model);
  const state = actor?.parameters.state;
  const steps = actor?.packed.menuChoice(viewerMenuPage.owner, button.group, state);
  if (!steps?.length) {
    window.showAppNotice("这个菜单选项暂无法执行。");
    return;
  }
  if (!steps.some(step => step.menuPage || step.toggle)) closeViewerMenu();
  runViewerSteps(steps, model, state, undefined, true, { manual: true, holdEnd: true }).catch(reportViewerError);
}

function reportViewerError(error) {
  native.reportRuntimeFailure?.("viewer-action");
  window.showAppNotice(error.message);
}

function startViewerIdle() {
  const events = view.viewerCostume?.idleEvents;
  if (!events?.length) return;
  const model = view.model;
  const actor = viewerActor(model);
  if (!actor) return;
  const state = actor.parameters.state;
  actor.motion.watchActionActivity(active => {
    if (active && view.model === model) actor.parameters.resetIdleProgress();
  });
  actor.parameters.scheduleIdle(events, () => {
    if (view.model !== model || !ownsPlayback() || !$("#loading").hidden || audioNode) return false;
    return !actor.motion.hasActiveAction(true) &&
      (actor.motion.group(0) === "idle" || model.internalModel.motionManager.state.currentPriority <= 1);
  }, group => {
    const steps = actor.packed.dragMotion(group, state);
    if (steps.length && actor.motion.claimLeave()) runViewerSteps(steps, model, state).catch(reportViewerError);
  });
}
window.viewerShake = () => {
  if (!ownsPlayback()) return;
  const model = view.model;
  if (model?.spineWorkshop) {
    model.spineWorkshop.shake();
    return;
  }
  const actor = viewerActor(model);
  if (!actor?.packed.hasShake) return;
  const state = actor.parameters.state;
  runViewerSteps(actor.packed.shake(state), model, state).catch(reportViewerError);
};

function runViewerSteps(steps, model, state, budget = { left: 128 }, forced = false, execution) {
  return executeViewerSteps(steps, model, state, budget, forced, playback.guard(execution));
}

async function executeViewerSteps(steps, model, state, budget, forced, execution) {
  const actor = viewerActor(model);
  if (!actor) return false;
  for (let i = 0; i < steps.length; i++) {
    const action = steps[i];
    if (viewerActor(model) !== actor || execution?.current?.() === false || --budget.left < 0) return false;
    if (action.texture) {
      const replacements = [action];
      while (steps[i + 1]?.texture) {
        if (--budget.left < 0) return false;
        replacements.push(steps[++i]);
      }
      if (!await replaceViewerTextures(model, replacements, execution?.current)) return false;
      continue;
    }
    if (action.event) {
      const gate = forced && action.motionGate ? { ...action.motionGate, priority: 9 } : action.motionGate;
      if (gate && !actor.motion.accepts(gate, execution)) return false;
      window.viewerInteraction.applyEvent(state, action.event, rule => actor.parameters.command(rule));
      continue;
    }
    if (action.invoke) {
      const root = viewerActor(actor.root);
      const target = action.invoke.owner === root?.packed.key ? actor.root :
        viewerSubmodels.get(action.invoke.owner)?.model;
      if (!target && action.invoke.requireActor) continue;
      const recipient = target ?? model;
      const selected = viewerActor(recipient);
      const nextState = recipient === model ? state : selected.parameters.state;
      const next = selected.packed.menuChoice(action.invoke.owner, action.invoke.group, nextState);
      const invocation = executeViewerSteps(next, recipient, nextState, budget, action.invoke.forced, execution);
      if (action.invoke.concurrent) invocation.catch(reportViewerError);
      else if (!await invocation) return false;
      continue;
    }
    if (action.delay) {
      await new Promise(resolve => setTimeout(resolve, action.delay));
      continue;
    }
    if (action.closeMenu) closeViewerMenu();
    if (action.toggle) send("loop", loops.has(action.toggle) ? 0 : 1, action.toggle);
    else if (action.menuPage) {
      if (!nativeMenuEnabled) continue;
      if (viewerMenuPage) {
        viewerMenuPage = action.menuPage;
        viewerMenuModel = model;
        renderViewerMenu();
      } else openViewerMenu(action.menuPage, model, execution?.menuAnchor);
    } else {
      const playback = forced && action.motion ? { ...action, priority: 9 } : action;
      if (await playViewerAction(playback, state, model, execution) === false) return false;
    }
  }
  return true;
}

const viewerTextureSets = new WeakMap();
async function replaceViewerTextures(model, replacements, current) {
  const valid = replacements.filter(({ slot }) => slot >= 0 && slot < model.textures.length);
  if (!valid.length) return true;
  let set = viewerTextureSets.get(model);
  if (!set) {
    set = { textures: new Map(model.textures.map(texture => [texture.baseTexture.resource?.url, texture])), revision: 0 };
    viewerTextureSets.set(model, set);
  }
  const revision = ++set.revision;
  const textures = await Promise.all(valid.map(async ({ texture: url }) => {
    const cached = set.textures.get(url);
    if (cached?.valid) return cached;
    const loaded = await PIXI.Texture.fromURL(url);
    set.textures.set(url, loaded);
    return loaded;
  }));
  const actor = viewerActor(model);
  if (!actor || revision !== set.revision || (current && !current())) return false;
  // A costume variant can use multiple atlases. Commit all slots before the next rendered frame.
  valid.forEach(({ slot }, i) => { model.textures[slot] = textures[i]; });
  view.app.prepareModel(model, actor.packed);
  scheduleWallpaperFrame();
  return true;
}

let avatarPointerRelease;
function avatarCoordinates(event) {
  if (!view.model || !$("#loading").hidden) return;
  // WebView's compatibility click can round a valid pointer release out of a narrow hit area.
  const release = avatarPointerRelease;
  const point = event.type === "click" && event.detail > 0 && release &&
    (event.pointerId === undefined || event.pointerId === release.pointerId) &&
    event.timeStamp >= release.timeStamp && event.timeStamp - release.timeStamp <= 350 &&
    Math.abs(event.clientX - release.clientX) < 1 && Math.abs(event.clientY - release.clientY) < 1 ? release : event;
  const rect = $("#canvas").getBoundingClientRect();
  const x = (point.clientX - rect.left) / rect.width;
  const y = (point.clientY - rect.top) / rect.height;
  if (x >= 0 && x < 1 && y >= 0 && y < 1) return { x, y };
}

function avatarOpaque({ x, y }) {
  const pixel = (Math.floor(y * touchRows) * touchColumns + Math.floor(x * touchColumns)) * 4;
  return view.app.readAlpha()[pixel + 3] >= 28;
}

function avatarRegion(event) {
  const coordinates = avatarCoordinates(event);
  if (coordinates) return hitAvatar(coordinates);
}

function hitAvatar(coordinates) {
  const x = coordinates.x * view.app.screen.width, y = coordinates.y * view.app.screen.height;
  if (view.model?.spineWorkshop) return view.model.spineWorkshop.hit(x, y);
  const model = workbenchModel();
  return model && view.roleTouch?.hit(model, x, y, () => avatarOpaque(coordinates), viewerActor(model)?.parameters);
}

function sceneTouchBoxes() {
  const model = workbenchModel();
  if (!model || !view.roleTouch) return [];
  return view.roleTouch.boxes(model, viewerActor(model)?.parameters).filter(({ box }) => Array.isArray(box) && box.length === 4 && box.every(Number.isFinite) &&
    box[0] < box[2] && box[1] < box[3]);
}

function updateSceneTouchFrames() {
  const editing = document.documentElement.classList.contains("scene-edit");
  const enabled = !pet && !wallpaper && !editing && Boolean(view.model) && previewTouchToggle.checked;
  if (enabled) sceneTouchColor = getComputedStyle(sceneTouchFrames).color;
  sceneTouchFrames.hidden = !enabled;
}

function drawSceneTouchFrames({ width, height }) {
  if (!width || !height) return;
  const density = Math.min(devicePixelRatio || 1, 2);
  const pixels = [Math.round(width * density), Math.round(height * density)];
  if (sceneTouchFrames.width !== pixels[0] || sceneTouchFrames.height !== pixels[1]) {
    [sceneTouchFrames.width, sceneTouchFrames.height] = pixels;
  }
  const context = sceneTouchFrames.getContext("2d");
  if (!context) return;
  context.setTransform(pixels[0] / width, 0, 0, pixels[1] / height, 0, 0);
  context.clearRect(0, 0, width, height);
  const model = workbenchModel();
  if (!model || !$("#loading").hidden || $("#canvas").style.pointerEvents === "none") return;

  const { internalModel, worldTransform } = model;
  const point = new PIXI.Point();
  context.lineJoin = "round";
  for (const { box, normalized } of sceneTouchBoxes()) {
    const [left, top, right, bottom] = box;
    const corners = [[left, top], [right, top], [right, bottom], [left, bottom]].map(([x, y]) => {
      point.set(normalized ? x * internalModel.pixelsPerUnit + internalModel.originalWidth / 2 : x,
        normalized ? y * internalModel.pixelsPerUnit + internalModel.originalHeight / 2 : y);
      // Reverse the same transforms that toModelPosition uses for touch input.
      internalModel.localTransform.apply(point, point);
      return worldTransform.apply(point);
    });
    if (corners.every(point => point.x < 0) || corners.every(point => point.x >= width) ||
        corners.every(point => point.y < 0) || corners.every(point => point.y >= height)) continue;
    context.beginPath();
    context.moveTo(corners[0].x, corners[0].y);
    for (const corner of corners.slice(1)) context.lineTo(corner.x, corner.y);
    context.closePath();
    context.strokeStyle = "rgba(255,255,255,.9)";
    context.lineWidth = 3;
    context.stroke();
    context.strokeStyle = sceneTouchColor;
    context.lineWidth = 1.4;
    context.stroke();
  }
}

function showViewerCaption(text, duration, delay = 0) {
  clearTimeout(viewerCaptionTimer);
  const show = () => {
    caption.textContent = text;
    viewerCaptionTimer = setTimeout(() => {
      viewerCaptionTimer = undefined;
      caption.textContent = "";
      caption.hidden = true;
      captionDrag.layout();
    }, Number.isFinite(duration) && duration > 0 ? Math.min(30000, duration) : 2800);
    window.setCaptionCardsEnabled(native.captionCardsEnabled());
  };
  if (delay > 0) viewerCaptionTimer = setTimeout(show, delay);
  else show();
}

function hideViewerCaption() {
  viewerCaptionRevision++;
  clearTimeout(viewerCaptionTimer);
  viewerCaptionTimer = undefined;
  caption.textContent = "";
  caption.hidden = true;
  captionDrag.layout();
}

async function playViewerAction(action, state = view.viewerParameters?.state, model = view.model, execution) {
  const actor = viewerActor(model);
  if (!actor) return false;
  execution = playback.guard(execution);
  if (!execution.current()) return false;
  const controller = actor.parameters;
  if (action.steps) return runViewerSteps(action.steps, model, state, undefined, Boolean(execution?.manual), execution);
  if (action.parameter) {
    controller.command(window.viewerInteraction.resolveOverride(action.parameter, state));
  }
  if (action.part) {
    controller.partCommand(window.viewerInteraction.resolveOverride(action.part, state));
  }
  if (action.mesh) actor.mesh.command(window.viewerRuntime.resolveMesh(action.mesh, state));
  if (action.dragCommand) controller.dragCommand(action.dragCommand,
    action.dragCommand.op === "begin" ? actor.packed.dragDefinitions(action.dragCommand.name, action.dragCommand.parameter) : []);
  if (action.hitCommand) controller.hitCommand(action.hitCommand);
  if (action.modelController) controller.controllerCommand(action.modelController);
  if (action.parameterLoopCommand) controller.parameterLoopCommand(action.parameterLoopCommand);
  if (action.motionProgress) actor.motion.motionProgress({ ...action.motionProgress,
    value: window.viewerInteraction.numericValue(action.motionProgress.value, state) });
  if (action.stopMotion !== undefined) actor.motion.stop(action.stopMotion === true ? 0 : action.stopMotion);
  if (action.motionEnabled && state) {
    const { key, idleLayer, group, enabled } = action.motionEnabled;
    state.motionEnabled.set(key, enabled);
    actor.motion.setIdleEnabled(idleLayer, group, enabled);
  }
  if (typeof action.mouseTracking === "boolean" && state) {
    controller.state.mouseTracking = action.mouseTracking;
    if (!action.mouseTracking) model.internalModel.focusController.focus(0, 0);
  }
  if (action.texture) {
    return replaceViewerTextures(model, [action], execution?.current);
  }
  if (action.stopSound) stopViewerSound(model, action.channel);
  if (typeof action.muteSound === "boolean") {
    muteViewerSound(model, action.channel, action.muteSound);
  }
  if (action.hideText) hideViewerCaption();
  if (action.caption) showViewerCaption(action.caption, action.duration, action.textDelay);
  if (action.control) {
    if (action.control.type === "layer") {
      const layer = view.roleLayerDisplay?.sprites.get(action.control.item);
      if (layer && model === view.model) layer.visible = !layer.visible;
      return;
    }
    send(action.control.type, action.control.item);
    return;
  }
  if (action.submodel) return updateViewerSubmodel(action.submodel, model);
  if (action.outfit) {
    const costume = view.session.catalog.costumes.find(item => item.viewerKey === action.outfit);
    if (costume) { send("costume", costume.id); return; }
    stopVoice();
    view.viewerOutfit = action.outfit;
    await selectCostume(view.costume);
    return;
  }
  if (action.clearExpression || action.nextExpression || action.expression) await actor.motion.expression(action);
  if (viewerActor(model) !== actor || execution?.current?.() === false) return false;
  const motion = action.motion ? actor.motion.play(action, execution, () => sound) : true;
  if (motion === false) return false;
  const sound = action.sound && !execution?.silent ? playViewerSound(model, action).then(async duration => {
    if (action.waitForCompletion && !action.motion && duration)
      await new Promise(resolve => setTimeout(resolve, Math.min(duration, 120000)));
  }) : undefined;
  const [played] = await Promise.all([motion, sound]);
  return played;
}

function avatarClick(event) {
  if (viewingSavedWallpaper()) return;
  const coordinates = avatarCoordinates(event);
  if (coordinates && view.model?.spineWorkshop) {
    view.model.spineWorkshop.tap(coordinates.x * view.app.screen.width, coordinates.y * view.app.screen.height);
    return;
  }
  const model = workbenchModel();
  if (!coordinates || !model || !view.roleTouch) return;
  const state = viewerActor(model)?.parameters.state;
  const regionHit = hitAvatar(coordinates);
  const interaction = view.roleTouch.resolve(regionHit, () => avatarOpaque(coordinates), state);
  if (!interaction) return;
  if ((interaction.kind === "menu" || interaction.kind === "native-menu") && !view.session.limited) {
    const performance = readPerformances(view.session.catalog.id);
    if (performance.enabled) {
      closeViewerMenu();
      if (!petMenu.hidden) showPetMenu(false);
      sendPerformance(performance);
      return;
    }
  }
  if (interaction.kind === "native-menu") {
    if (!nativeMenuEnabled) return;
    const packed = viewerActor(model)?.packed;
    const menuArea = packed?.nativeMenuArea(regionHit);
    const anchor = window.viewerMenu.hitBounds(model, menuArea, avatarCanvas.getBoundingClientRect(),
      view.app.screen, packed?.modern);
    if (!interaction.steps) openViewerMenu(interaction.menu, model, anchor);
    else if (viewerMenuPage) closeViewerMenu();
    else runViewerSteps(interaction.steps, model, state, undefined, true,
      { manual: true, holdEnd: true, menuAnchor: anchor }).catch(reportViewerError);
    return;
  }
  if (viewerMenuPage) return;
  if (interaction.kind === "menu") {
    if (interaction.viewer ? interaction.configured && thirdPartyMenuEnabled : touchMenuEnabled) showPetMenu();
    return;
  }
  if (interaction.kind === "viewer") {
    playViewerAction(interaction.action, state, model, { manual: true, holdEnd: true })
      .catch(reportViewerError);
    return;
  }
  const { region } = interaction;
  if (region === "wardrobe") playInteraction("costume");
  else if (region === "voice" || region === "expression") playInteraction(region);
  else if (region) playInteraction("action", (item) => actionMatchesRegion(item, region));
}

function actionMatchesRegion(item, region) {
  return item.categories ? item.categories.includes(region) : item.category === region;
}

$("#choose").onclick = () => native.pickModel();
$("#replace").onclick = () => window.openModelLibrary?.();
for (const selector of ["#toggle", "#exit-pet"]) $(selector).onclick = () => native.togglePet();
for (const selector of ["#reset", "#pet-reset"]) $(selector).onclick = () => send("reset");
$("#open-panel").onclick = () => { showPetMenu(false); native.openPanel(); };
$("#close-pet-menu").onclick = () => showPetMenu(false);
if (pet) {
  const lock = $("#pet-placement-lock");
  window.setDesktopPlacementLocked = locked => {
    if (!locked) cancelViewerItem();
    lock.setAttribute("aria-pressed", String(locked));
    lock.textContent = locked ? "解锁桌宠" : "锁定桌宠";
  };
  window.setDesktopPlacementLocked(native.desktopPlacementLocked());
  lock.hidden = false;
  lock.onclick = () => native.setDesktopPlacementLocked(lock.getAttribute("aria-pressed") !== "true");
}
petMenuButton.onclick = () => showPetMenu();
if (pet) petMenuButton.addEventListener("transitionend", event => {
  if (event.propertyName === "visibility" || event.propertyName === "opacity") reportShortcutMenuBounds();
});
$("#placement").onclick = () => {
  const homeOnly = native.homeOnly();
  refreshPetPlacement(homeOnly);
  $("#favorite-interactions").checked = native.interactionFavoritesOnly();
  updateTouchMenuSetting();
  $("#usage-access").hidden = !homeOnly || native.canUseHomeMode();
  if (!settings.open) {
    native.settingsVisible(true);
    settings.showModal();
  }
};
$("#settings-close").onclick = () => settings.close();
const openPerformance = createPerformanceEditor({
  read: () => view.session && !view.session.limited && {
    model: view.session.version,
    catalog: view.session.catalog,
    costume: view.costume,
    ...readPerformances(view.session.catalog.id),
  },
  setEnabled: setPerformanceEnabled,
  uploadVoice: (model, caption) => native.pickVoice(model, caption),
  saveCaption(model, flag, caption) {
    if (view.session?.version !== model || !native.updateVoiceCaption(model, flag, caption)) {
      throw new Error("无法保存语音字幕，请检查模型记录。");
    }
    const voice = view.session.catalog.voices.find(item => item.flag === flag);
    if (voice) voice.caption = caption;
  },
  async removeVoice(model, flag) {
    const confirmed = await new Promise(resolve => showAppPrompt(null, "删除语音",
      "删除这条上传语音，并从使用它的演出组中移除？", "删除", resolve));
    if (!confirmed) return false;
    if (view.session?.version !== model || !native.removeUploadedVoice(model, flag)) {
      throw new Error("无法删除这条语音。");
    }
    const session = await data("/session");
    if (view.session?.version === session?.version) view.session.catalog.voices = session.catalog.voices;
    return true;
  },
  save: (model, outfit, preset, group) => writePerformances(model, ({ groups }) =>
    updateOutfitPerformances(groups, outfit, preset, group)),
  onVisibility: syncAppModalVisibility,
});
$("#open-performance").onclick = () => {
  settings.close();
  openPerformance();
};
const permissions = $("#permission-config");
$("#open-permissions").onclick = () => {
  if (!permissions.open) permissions.showModal();
  syncAppModalVisibility();
  native.refreshPermissions();
};
$("#close-permissions").onclick = () => permissions.close();
permissions.addEventListener("close", syncAppModalVisibility);
permissions.querySelectorAll("[data-permission]").forEach(control => {
  control.onclick = () => native.openPermission(control.dataset.permission);
});
const diagnostics = $("#runtime-diagnostics");
const diagnosticStates = new Map([
  ["已开启", "active"], ["已显示", "active"], ["运行中", "active"], ["已应用", "active"], ["就绪", "active"],
  ["未开启", "inactive"], ["未显示", "inactive"], ["未运行", "inactive"], ["未应用", "inactive"], ["暂无记录", "inactive"],
]);

function renderDiagnosticSection(content) {
  const [heading, ...lines] = content.split("\n");
  const section = document.createElement("section");
  const title = document.createElement("h3");
  title.textContent = heading;
  section.append(title);
  const fields = document.createElement("dl");
  let record;
  for (const line of lines) {
    const separator = line.indexOf("  ");
    const label = separator < 0 ? "" : line.slice(0, separator);
    const value = separator < 0 ? line : line.slice(separator + 2);
    if (heading === "系统进程退出记录") {
      if (label === "应用主进程" || label === "桌宠与壁纸进程") {
        record = document.createElement("article");
        const meta = document.createElement("div");
        const process = document.createElement("strong");
        const time = document.createElement("span");
        meta.className = "diagnostics-exit-meta";
        process.textContent = label;
        time.textContent = value;
        meta.append(process, time);
        record.append(meta);
        section.append(record);
      } else {
        const detail = document.createElement("p");
        detail.textContent = label === "退出前状态" ? `${label}　${value}` : line;
        (record || section).append(detail);
      }
    } else if (label) {
      const row = document.createElement("div");
      const term = document.createElement("dt");
      const detail = document.createElement("dd");
      term.textContent = label;
      detail.textContent = value;
      const state = diagnosticStates.get(value);
      if (state) detail.dataset.state = state;
      row.classList.toggle("diagnostics-wide", value.length > 32 || label.length > 8 || /^\d{2}-\d{2} \d{2}:\d{2}:\d{2} /.test(value));
      row.append(term, detail);
      fields.append(row);
    } else if (value) {
      const detail = document.createElement("p");
      detail.textContent = value;
      section.append(detail);
    }
  }
  if (fields.childElementCount) section.append(fields);
  return section;
}

$("#open-diagnostics").onclick = () => {
  const report = diagnostics.querySelector(".diagnostics-report");
  const sections = native.runtimeDiagnostics().split("\n\n");
  const scene = window.sceneLayers;
  const classes = document.documentElement.classList;
  const panelMode = scene?.savedPreviewOpen ? "已保存壁纸预览（只读）" : classes.contains("scene-edit")
    ? "壁纸设置" : classes.contains("immersive-preview") ? "纯享" : "控制面板";
  const menuEnabled = usesThirdPartyMenu() ? thirdPartyMenuEnabled : touchMenuEnabled;
  const playback = ["当前面板与播放",
    "模型  " + (!$("#loading").hidden ? "加载中" : view.model ? "已显示" : "未显示"),
    "当前视图  " + panelMode,
    "字幕  " + (captionCardsEnabled ? "已开启" : "未开启"),
    "触控菜单  " + (menuEnabled ? "已开启" : "未开启")];
  if (view.session) playback.push("角色  " + view.session.catalog.name);
  if (view.session && !view.session.limited) {
    const { enabled, groups } = readPerformances(view.session.catalog.id);
    playback.push("可用内容  " + Object.keys(names).map(kind => names[kind] + " " + items(kind).length).join(" · "),
      "循环  " + ([...loops].map(kind => names[kind]).join("、") || "未开启"),
      `演出模式  ${enabled ? "已开启" : "未开启"} · ${Object.values(groups).flatMap(outfitPerformances).length} 个演出组`);
  } else if (view.session) {
    playback.push("模型模式  " + (view.viewer ? "第三方互动模型" : "基础预览"));
  }
  const layers = scene?.layers || [];
  const materials = ["应用内素材与预览", "图层  " + layers.length,
    "素材  " + layers.filter(layer => layer.media).length + " · 特效  " + layers.filter(layer => layer.kind === "effect").length,
    "可见素材  " + (scene?.mediaReady() ? "就绪" : "未就绪"),
    "默认背景配色  " + $("#theme-current").textContent,
    "触控边框  " + (previewTouchToggle.checked ? "已开启" : "未开启"),
    "背景微动  " + (!native.hasWallpaperTilt() ? "设备不支持" : native.wallpaperTiltEnabled() ? "已开启" : "未开启"),
    "视线跟随  " + (native.wallpaperGazeEnabled() ? "已开启" : "未开启")];
  sections.splice(-1, 0, playback.join("\n"), materials.join("\n"));
  report.replaceChildren(...sections.filter(Boolean).map(renderDiagnosticSection));
  diagnostics.showModal();
  report.scrollTop = 0;
  syncAppModalVisibility();
};
diagnostics.addEventListener("close", syncAppModalVisibility);
settings.addEventListener("close", () => {
  syncAppModalVisibility();
  revealPreviewControls();
});
function syncAppModalVisibility() {
  native.settingsVisible(!!document.querySelector("dialog[open]"));
}
window.showAppPrompt = (id, title, message, action, callback, alternative) => {
  promptId = id;
  promptCallback = callback;
  appPrompt.returnValue = "";
  $("#app-prompt-title").textContent = title;
  const text = $("#app-prompt-message");
  text.textContent = message;
  text.hidden = !message;
  $("#app-prompt-cancel").hidden = !action;
  const alternate = $("#app-prompt-alternate");
  alternate.hidden = !alternative;
  alternate.textContent = alternative || "";
  $("#app-prompt-confirm").textContent = action || "知道了";
  if (!appPrompt.open) appPrompt.showModal();
  syncAppModalVisibility();
};
appPrompt.addEventListener("close", () => {
  syncAppModalVisibility();
  const confirmed = appPrompt.returnValue === "confirm";
  if (promptCallback) promptCallback(confirmed, appPrompt.returnValue);
  else if (Number.isInteger(promptId)) native.answerPrompt(promptId, appPrompt.returnValue);
  revealPreviewControls();
});
window.showAppNotice = (message) => {
  const notice = $("#app-notice");
  if (pet) {
    const canvas = $("#canvas");
    notice.style.left = canvas.clientWidth * desktopModelScale / 2 + "px";
    notice.style.top = canvas.clientHeight * desktopModelScale - 70 + "px";
    notice.style.maxWidth = Math.max(0, canvas.clientWidth * desktopModelScale - 28) + "px";
  }
  notice.textContent = message;
  notice.hidden = false;
  clearTimeout(noticeTimer);
  noticeTimer = setTimeout(() => { notice.hidden = true; }, 3200);
};
settings.addEventListener("click", (event) => {
  if (event.target !== settings) return;
  const rect = settings.getBoundingClientRect();
  if (event.clientX < rect.left || event.clientX > rect.right || event.clientY < rect.top || event.clientY > rect.bottom) {
    settings.close();
  }
});
$("#mode-top").onchange = () => {
  $("#usage-access").hidden = true;
  native.setHomeOnly(false);
};
$("#mode-home").onchange = () => {
  if (native.canUseHomeMode()) native.setHomeOnly(true);
  else {
    refreshPetPlacement(native.homeOnly());
    $("#usage-access").hidden = false;
  }
};
$("#grant-usage").onclick = () => native.setHomeOnly(true);
function refreshPetPlacement(homeOnly) {
  const selected = native.selectedAppsEnabled();
  $("#mode-top").checked = !homeOnly && !selected;
  $("#mode-home").checked = homeOnly && !selected;
  $("#mode-apps").checked = selected;
  $("#edit-pet-apps").hidden = !selected;
}
const petAppPicker = $("#pet-app-picker"), petAppSearch = $("#pet-app-search"), petAppList = $("#pet-app-list");
const savePetApps = $("#save-pet-apps");
let selectablePetApps, selectedPetApps;
function renderPetAppPicker() {
  if (!petAppPicker.open) return;
  const hasPermission = native.canUseHomeMode();
  $("#pet-app-access").hidden = hasPermission;
  savePetApps.disabled = !hasPermission || !selectedPetApps.size;
  const query = petAppSearch.value.trim().toLowerCase();
  const options = selectablePetApps.filter(app => `${app.label} ${app.id}`.toLowerCase().includes(query));
  $("#pet-app-empty").hidden = options.length > 0;
  petAppList.hidden = options.length === 0;
  petAppList.replaceChildren(...options.map(app => {
    const option = document.createElement("label"), check = document.createElement("input");
    const name = document.createElement("span"), mark = document.createElement("span");
    name.textContent = app.label;
    mark.className = "pet-app-mark";
    mark.setAttribute("aria-hidden", "true");
    check.type = "checkbox";
    check.checked = selectedPetApps.has(app.id);
    check.onchange = () => {
      if (check.checked) selectedPetApps.add(app.id);
      else selectedPetApps.delete(app.id);
      savePetApps.disabled = !native.canUseHomeMode() || !selectedPetApps.size;
    };
    option.append(check, name, mark);
    return option;
  }));
}
function openPetAppPicker() {
  selectablePetApps = JSON.parse(native.launchableApps()).sort((a, b) => a.label.localeCompare(b.label, "zh"));
  selectedPetApps = new Set(JSON.parse(native.selectedApps()));
  petAppSearch.value = "";
  petAppPicker.showModal();
  renderPetAppPicker();
}
$("#mode-apps").onchange = $("#edit-pet-apps").onclick = openPetAppPicker;
$("#pet-app-grant").onclick = () => native.openPermission("usage");
petAppSearch.oninput = renderPetAppPicker;
petAppSearch.onkeydown = event => {
  if (event.key === "Enter") event.preventDefault();
};
document.addEventListener("visibilitychange", renderPetAppPicker);
addEventListener("focus", renderPetAppPicker);
savePetApps.onclick = event => {
  if (native.setSelectedApps(JSON.stringify([...selectedPetApps]))) return;
  event.preventDefault();
  renderPetAppPicker();
  showAppNotice("无法保存桌宠显示应用");
};
petAppPicker.addEventListener("close", () => refreshPetPlacement(native.homeOnly()));
$("#pure-preview-toggle").onchange = (event) => {
  setControlsCollapsed(event.target.checked, true);
  settings.close();
};
$("#favorite-interactions").onchange = (event) => native.setInteractionFavoritesOnly(event.target.checked);
for (const toggle of captionToggles) {
  toggle.checked = captionCardsEnabled;
  toggle.onchange = () => {
    window.setCaptionCardsEnabled(toggle.checked);
    native.setCaptionCardsEnabled(toggle.checked);
  };
}
const avatarCanvas = $("#canvas");
const previewStage = $("#stage");

function viewerItemPoint(drag, x, y) {
  return drag.model.toModelPosition(new PIXI.Point((x - drag.rect.left) * drag.scaleX,
    (y - drag.rect.top) * drag.scaleY));
}

function startViewerItem(id, x, y) {
  if (viewerItemPress || !view.model || !$("#loading").hidden || !viewerMenuElement.hidden) return false;
  const rect = avatarCanvas.getBoundingClientRect();
  if (!rect.width || !rect.height || x < rect.left || x >= rect.right || y < rect.top || y >= rect.bottom) return false;
  const scaleX = view.app.screen.width / rect.width;
  const scaleY = view.app.screen.height / rect.height;
  const children = view.app.stage.children;
  for (let i = children.length - 1; i >= 0; i--) {
    const model = children[i];
    const actor = viewerActor(model);
    if (!actor || !model.visible || !model.renderable || model.alpha <= 0) continue;
    const { packed, parameters } = actor;
    const screenX = (x - rect.left) * scaleX, screenY = (y - rect.top) * scaleY;
    const exactItems = packed.dragAt(model, screenX, screenY, 0, parameters.canDrag);
    const hitItems = exactItems.length ? exactItems : packed.dragAt(model, screenX, screenY,
      8 * Math.max(scaleX, scaleY), parameters.canDrag);
    const items = [...parameters.takeArmed(), ...hitItems];
    const releaseArea = packed.releaseAt(model, screenX, screenY, parameters.canHit);
    if (!items.length && !releaseArea) continue;
    const zoom = Math.max(1, view.sceneCharacterTransform?.scale ?? 1);
    const threshold = exactItems.some(item => item.type === 0) ? 3 : 8;
    const drag = { id, actor, model, rect, scaleX, scaleY, x, y, zoom, threshold, items, releaseArea };
    drag.last = viewerItemPoint(drag, x, y);
    const pressing = items.filter(item => item.type === 2);
    viewerItemPress = drag;
    if (pressing.length) {
      drag.active = true;
      drag.active = parameters.start(pressing);
    }
    return viewerItemPress === drag;
  }
  return false;
}

function moveViewerItem(id, x, y) {
  const drag = viewerItemPress;
  if (drag?.id !== id) return false;
  if (!drag.claimed) {
    if (Math.hypot(x - drag.x, y - drag.y) < drag.threshold) return drag.active;
    drag.claimed = true;
    drag.active = drag.actor.parameters.start(drag.items.filter(item => item.type !== 2), drag.active);
  }
  if (drag.active && viewerItemPress === drag) {
    const position = viewerItemPoint(drag, x, y);
    drag.actor.parameters.move({ x: position.x - drag.last.x, y: position.y - drag.last.y }, drag.zoom);
    drag.last = position;
  }
  return true;
}

function finishViewerItem(id, canceled) {
  const drag = viewerItemPress;
  if (drag?.id !== id) return false;
  viewerItemPress = undefined;
  const { actor, model, releaseArea } = drag;
  if (drag.active) actor.parameters.finish(canceled);
  let handledRelease = false;
  if (!canceled && releaseArea && viewerActor(model) === actor && actor.parameters.canHit(releaseArea)) {
    const { state } = actor.parameters;
    const steps = actor.packed.dragMotion(releaseArea.upMotion, state);
    handledRelease = steps.length > 0;
    void runViewerSteps(steps, model, state, undefined, true, { manual: true, holdEnd: true }).catch(reportViewerError);
  }
  return handledRelease || drag.active || drag.claimed;
}

function cancelViewerItem(model) {
  if (viewerItemPress && (!model || viewerItemPress.model === model)) finishViewerItem(viewerItemPress.id, true);
}

let suppressDesktopItemClick = false;
if (pet || wallpaper) {
  avatarCanvas.addEventListener("pointerdown", event => {
    if (!event.isPrimary) { cancelViewerItem(); return; }
    suppressDesktopItemClick = false;
    if (event.button !== 0 || (pet && $("#pet-placement-lock").getAttribute("aria-pressed") !== "true")) return;
    if (startViewerItem(event.pointerId, event.clientX, event.clientY)) avatarCanvas.setPointerCapture(event.pointerId);
  });
  avatarCanvas.addEventListener("pointermove", event => moveViewerItem(event.pointerId, event.clientX, event.clientY));
  for (const type of ["pointerup", "pointercancel", "lostpointercapture"]) {
    avatarCanvas.addEventListener(type, event => {
      if (finishViewerItem(event.pointerId, type !== "pointerup")) suppressDesktopItemClick = true;
    });
  }
}
const spinePointer = window.spineWorkshop.bindPointerSurface(avatarCanvas, () => {
  const root = document.documentElement.classList;
  if (!$("#loading").hidden || viewingSavedWallpaper() ||
      (root.contains("scene-edit") && !root.contains("scene-preview"))) return;
  return view.model?.spineWorkshop;
}, event => {
  const point = avatarCoordinates(event);
  if (point) return {x: point.x * view.app.screen.width, y: point.y * view.app.screen.height};
});
let previewGazePointer;
function previewGesturesLocked() {
  return !pet && !wallpaper && previewGestureToggle.checked && !document.documentElement.classList.contains("scene-edit");
}

function followPreviewPointer(event) {
  if (!$("#settings-gaze").checked || view.viewerParameters?.state.mouseTracking === false || !avatarCoordinates(event)) return;
  window.wallpaperGaze(event.clientX / innerWidth, event.clientY / innerHeight);
}
function releasePreviewGaze() {
  previewGazePointer = undefined;
  window.wallpaperGaze();
}

if (!pet && !wallpaper) {
  previewStage.addEventListener("pointerdown", event => {
    if (!event.isPrimary || event.button !== 0) return;
    previewGestureShortcutPressed = previewGestureShortcut.contains(event.target);
    if (!previewGestureShortcut.classList.contains("preview-lock-idle")) revealPanelGestureShortcut(true);
    if (!canTapPreviewBackground(event)) return;
    if (previewGesturesLocked()) previewGazePointer = event.pointerId;
    followPreviewPointer(event);
  }, true);
  previewStage.addEventListener("pointermove", event => {
    if (event.isPrimary && (previewGazePointer === event.pointerId || canTapPreviewBackground(event))) {
      followPreviewPointer(event);
    }
  }, true);
  for (const type of ["pointerup", "pointercancel"]) {
    previewStage.addEventListener(type, event => {
      if (!event.isPrimary) return;
      if (type === "pointercancel") previewGestureShortcutPressed = false;
      // WebView can dispatch the compatibility click after pointerup. A drag without a click still wakes the button.
      if (previewGestureShortcut.classList.contains("preview-lock-idle")) {
        clearTimeout(previewGestureShortcutTimer);
        previewGestureShortcutTimer = setTimeout(revealPanelGestureShortcut, 350);
      } else {
        revealPanelGestureShortcut();
      }
      releasePreviewGaze();
    }, true);
  }
  previewStage.addEventListener("lostpointercapture", event => {
    if (event.target === previewStage && previewGazePointer === event.pointerId) releasePreviewGaze();
  });
  previewStage.addEventListener("pointerleave", () => {
    if (previewGazePointer === undefined) releasePreviewGaze();
  });
}
avatarCanvas.addEventListener("pointerdown", () => { avatarPointerRelease = undefined; }, true);
avatarCanvas.addEventListener("pointercancel", () => { avatarPointerRelease = undefined; }, true);
avatarCanvas.addEventListener("pointerup", event => {
  if (event.isPrimary && event.button === 0) avatarPointerRelease = event;
}, true);
avatarCanvas.addEventListener("contextmenu", event => event.preventDefault());
avatarCanvas.onclick = (event) => {
  if (suppressDesktopItemClick && event.detail > 0) return;
  if (document.documentElement.classList.contains("scene-edit")) {
    if (document.documentElement.classList.contains("scene-preview")) avatarClick(event);
    return;
  }
  avatarClick(event);
  if (pet && !petMenuButton.hidden) revealShortcutMenuButton();
  revealWallpaperMenuOnTap(event.clientX, event.clientY);
};
const backgroundTapInterval = 450;
const backgroundTapSlop = 16;
let backgroundPress, backgroundTap, backgroundClick, previewEdgeTimer;
function cancelPreviewTouch() {
  backgroundPress = backgroundTap = null;
  clearTimeout(previewEdgeTimer);
}
function canTapPreviewBackground(event) {
  return view.session && view.model && $("#loading").hidden && previewStage.contains(event.target) &&
    !document.documentElement.classList.contains("scene-edit") && !event.target.closest("#caption, #pet-menu, #viewer-menu, #spine-appearance, button");
}
function hiddenPreviewEdge(clientY) {
  const root = document.documentElement;
  if (!root.classList.contains("immersive-preview") || root.classList.contains("scene-edit")) return;
  const { top, bottom } = previewStage.getBoundingClientRect();
  const edge = clientY < top + 64 ? "top" : clientY > bottom - 64 ? "bottom" : null;
  if (edge && root.classList.contains("preview-" + edge + "-hidden")) return edge;
}
if (!pet && !wallpaper) {
  // Android WebView can drop compatibility clicks. Count completed pointer taps instead.
  document.addEventListener("pointerdown", (event) => {
    backgroundClick = false;
    if (!event.isPrimary || event.button !== 0 || !canTapPreviewBackground(event)) {
      cancelPreviewTouch();
      return;
    }
    clearTimeout(previewEdgeTimer);
    backgroundPress = { id: event.pointerId, x: event.clientX, y: event.clientY, time: event.timeStamp };
  }, true);
  document.addEventListener("pointermove", (event) => {
    if (backgroundPress?.id === event.pointerId &&
        Math.hypot(event.clientX - backgroundPress.x, event.clientY - backgroundPress.y) > backgroundTapSlop) {
      cancelPreviewTouch();
    }
  }, true);
  document.addEventListener("pointercancel", (event) => {
    if (backgroundPress?.id === event.pointerId) cancelPreviewTouch();
  }, true);
  document.addEventListener("pointerup", (event) => {
    const press = backgroundPress;
    if (press?.id !== event.pointerId) return;
    backgroundPress = null;
    if (event.timeStamp - press.time > 280 ||
        Math.hypot(event.clientX - press.x, event.clientY - press.y) > backgroundTapSlop || !canTapPreviewBackground(event)) {
      cancelPreviewTouch();
      return;
    }
    const coordinates = event.target.closest("#canvas") && avatarCoordinates(event);
    if (coordinates && (hitAvatar(coordinates) || view.app.readAlpha(coordinates) >= 28)) {
      backgroundTap = null;
      clearTimeout(previewEdgeTimer);
      return;
    }
    backgroundClick = true;
    const last = backgroundTap;
    if (last?.session === view.session && last.collapsed === controlsCollapsed &&
        press.time - last.time <= backgroundTapInterval && Math.hypot(press.x - last.x, press.y - last.y) <= 42) {
      backgroundTap = null;
      setControlsCollapsed(!controlsCollapsed, true);
      return;
    }
    backgroundTap = { x: press.x, y: press.y, time: event.timeStamp, session: view.session, collapsed: controlsCollapsed };
    const edge = hiddenPreviewEdge(event.clientY);
    if (edge) {
      // Keep the edge clear for the second tap before showing the toolbar.
      previewEdgeTimer = setTimeout(() => revealPreviewControls(edge), backgroundTapInterval);
    }
  }, true);
}
previewStage.addEventListener("click", (event) => {
  if (event.target.closest("#spine-appearance, #preview-gesture-shortcut")) return;
  if (previewGestureShortcut.classList.contains("preview-lock-idle")) revealPanelGestureShortcut();
  if ((backgroundClick && event.detail > 0) || window.sceneLayers?.ignoreGestureClick(event)) {
    backgroundClick = false;
    event.preventDefault();
    event.stopImmediatePropagation();
    return;
  }
  const edge = hiddenPreviewEdge(event.clientY);
  if (!edge) return;
  if (event.target.closest("#canvas") && avatarRegion(event)) return;
  revealPreviewControls(edge);
  event.stopPropagation();
}, { capture: true });
$("#toolbar").addEventListener("pointerdown", () => revealPreviewControls("top"));
$(".title-row").addEventListener("pointerdown", () => revealPreviewControls("bottom"));
$("#filter").oninput = () => { renderItems(); rewindRoleList(); };
$("#favorites").onclick = () => { showFavorites = !showFavorites; setTab(view.tab, true); };
$("#loop").onclick = () => send("loop", Number(!loops.has(view.tab)), view.tab);
document.querySelectorAll("[data-tab]").forEach((node) => { node.onclick = () => setTab(node.dataset.tab, view.tab !== node.dataset.tab); });
document.querySelectorAll("[data-loop]").forEach((node) => {
  node.onclick = () => send("loop", Number(!loops.has(node.dataset.loop)), node.dataset.loop);
});

if (!pet && !wallpaper) {
  for (const key of Object.keys(localStorage)) {
    if (key.startsWith("performances:") &&
        native.migratePerformanceSettings(key.slice("performances:".length), localStorage.getItem(key))) {
      localStorage.removeItem(key);
    }
  }
}
refreshModel().catch((error) => reportError(error.message));

if (!pet && !wallpaper) {
  const panel = $("#controls");
  const player = $("#player");
  const title = $(".title-row");
  const landscapePanel = matchMedia("(min-width: 620px) and (orientation: landscape)");
  let titleHeight = 0;
  const updateListDock = () => {
    const page = document.scrollingElement;
    panel.classList.toggle("list-docked", page.scrollHeight - page.clientHeight - page.scrollTop <= 1);
    if (landscapePanel.matches) {
      // The grid reserves the expanded height so the scroll range stays fixed as the panes grow.
      const remaining = Math.max(0, titleHeight - page.scrollTop);
      player.style.setProperty("--landscape-title-visible", remaining + "px");
    }
  };
  const measureTitle = () => {
    titleHeight = title.getBoundingClientRect().height;
    updateListDock();
  };
  window.addEventListener("scroll", () => {
    updateListDock();
    positionViewerMenu();
  }, { passive: true });
  landscapePanel.addEventListener("change", measureTitle);
  new ResizeObserver(measureTitle).observe(title, { box: "border-box" });
  new ResizeObserver(updateListDock).observe(document.body);
  measureTitle();
}

function scheduleWallpaperFrame() {
  if (!wallpaper) return;
  clearTimeout(wallpaperFrameTimer);
  if (!wallpaperVisible || !view.model) return;
  const deadline = performance.now() + 1800;
  const waitForMedia = () => {
    if (window.sceneLayers?.mediaReady() === false && performance.now() < deadline) {
      wallpaperFrameTimer = setTimeout(waitForMedia, 80);
      return;
    }
    native.wallpaperFrameReady();
  };
  wallpaperFrameTimer = setTimeout(waitForMedia, 0);
}

function usesThirdPartyMenu() {
  return Boolean(view.session?.viewerPackage || view.session?.limited);
}

function updateTouchMenuSetting() {
  const enabled = usesThirdPartyMenu() ? thirdPartyMenuEnabled : touchMenuEnabled;
  for (const toggle of touchMenuToggles) toggle.checked = enabled;
}

window.setTouchMenuEnabled = (enabled, thirdParty = false) => {
  if (thirdParty) thirdPartyMenuEnabled = enabled;
  else touchMenuEnabled = enabled;
  updateTouchMenuSetting();
  if (!enabled && thirdParty === usesThirdPartyMenu() && !petMenu.hidden) showPetMenu(false);
  updateThirdPartyMenuButton();
};
window.setNativeMenuEnabled = enabled => {
  nativeMenuEnabled = enabled;
  for (const toggle of nativeMenuToggles) toggle.checked = enabled;
  if (!enabled) closeViewerMenu();
};
updateTouchMenuSetting();
window.setNativeMenuEnabled(nativeMenuEnabled);
for (const toggle of nativeMenuToggles) {
  toggle.onchange = () => {
    window.setNativeMenuEnabled(toggle.checked);
    native.setNativeMenuEnabled(toggle.checked);
  };
}
for (const toggle of touchMenuToggles) {
  toggle.onchange = () => {
    const enabled = toggle.checked;
    const thirdParty = usesThirdPartyMenu();
    window.setTouchMenuEnabled(enabled, thirdParty);
    native.setTouchMenuEnabled(enabled, thirdParty);
  };
}

window.setWallpaperVisible = (visible) => {
  wallpaperVisible = visible;
  if (!visible) {
    cancelViewerItem();
    stopVoice();
    closeViewerMenu();
  }
  if (visible) view.app?.resume();
  else view.app?.pause();
  updateThirdPartyMenuButton();
  window.sceneLayers?.setVisible(visible);
  scheduleWallpaperFrame();
};
let wallpaperItemTapUntil = 0;
window.wallpaperTap = (x, y) => {
  if (performance.now() < wallpaperItemTapUntil) return;
  window.sceneLayers?.tapEffect(x, y);
  const clientX = x * innerWidth, clientY = y * innerHeight;
  const target = document.elementFromPoint(clientX, clientY);
  if (target?.closest("#pet-menu, #pet-menu-button, #viewer-menu")) target.closest("button")?.click();
  else if (target?.closest("#canvas")) avatarClick({clientX, clientY});
  revealWallpaperMenuOnTap(clientX, clientY);
};
window.wallpaperPointer = (phase, x, y) => {
  const clientX = x * innerWidth, clientY = y * innerHeight, pointerId = -1;
  if (phase === "down") {
    wallpaperItemTapUntil = 0;
    if (!document.elementFromPoint(clientX, clientY)?.closest("#canvas")) return;
    if (view.model?.spineWorkshop?.hasPressMotions) {
      spinePointer.down({clientX, clientY, pointerId, isPrimary: true, button: 0});
    } else startViewerItem(pointerId, clientX, clientY);
  } else if (phase === "move") {
    moveViewerItem(pointerId, clientX, clientY);
  } else if (phase === "up") {
    moveViewerItem(pointerId, clientX, clientY);
    if (finishViewerItem(pointerId, false)) wallpaperItemTapUntil = performance.now() + 240;
    spinePointer.up({pointerId});
  } else {
    finishViewerItem(pointerId, true);
    spinePointer.cancel({pointerId});
  }
};
window.reloadAppliedWallpaper = () => {
  window.refreshAppTheme?.();
  window.setCaptionCardsEnabled(native.captionCardsEnabled());
  window.setTouchMenuEnabled(native.touchMenuEnabled(), false);
  window.setTouchMenuEnabled(native.thirdPartyMenuEnabled(), true);
  window.setNativeMenuEnabled(native.nativeMenuEnabled());
  window.sceneLayers?.reloadDesktopScene();
  refreshModel().catch(error => reportError(error.message));
};
window.releaseDesktopGaze = () => {
  if (!pet || !desktopGaze) return;
  clearTimeout(desktopGazeTimer);
  desktopGazeTimer = setTimeout(() => window.wallpaperGaze(), 180);
};
window.wallpaperGaze = (x, y) => {
  const model = view.model;
  const internal = model?.internalModel;
  if (pet) {
    desktopGaze = null;
    clearTimeout(desktopGazeTimer);
  }
  if (!internal) return;
  if (!Number.isFinite(x) || !Number.isFinite(y)) return internal.focusController.focus(0, 0);
  if (view.viewerParameters?.state.mouseTracking === false) return;
  const rect = $("#canvas").getBoundingClientRect();
  if (!rect.width || !rect.height) return;
  const point = model.toModelPosition(new PIXI.Point(
    (x * innerWidth - rect.left) * view.app.screen.width / rect.width,
    (y * innerHeight - rect.top) * view.app.screen.height / rect.height));
  internal.focusController.focus(point.x * 2 / internal.originalWidth - 1,
    1 - point.y * 2 / internal.originalHeight);
  if (pet) desktopGaze = internal.focusController;
};
window.addEventListener("scene-editor-change", () => {
  cancelViewerItem();
  showPetMenu(false);
  updateControlsVisibility();
  updateSceneTouchFrames();
  updateLoopOwner();
});
function setPreviewGestureLock(locked) {
  previewGestureToggle.checked = locked;
  for (const shortcut of previewGestureShortcuts) shortcut.setAttribute("aria-pressed", String(locked));
  localStorage.setItem("previewGestureLock", String(locked));
  if (!locked) {
    cancelViewerItem();
    if (previewGazePointer !== undefined) releasePreviewGaze();
  }
}

for (const shortcut of previewGestureShortcuts) {
  shortcut.setAttribute("aria-pressed", String(previewGestureToggle.checked));
  shortcut.onclick = (event) => {
    if (shortcut === previewGestureShortcut && event.detail > 0 && !previewGestureShortcutPressed) return;
    setPreviewGestureLock(!previewGestureToggle.checked);
    revealPanelGestureShortcut();
  };
}
previewGestureToggle.onchange = () => setPreviewGestureLock(previewGestureToggle.checked);
previewTouchToggle.onchange = () => {
  localStorage.setItem("previewTouchFrames", String(previewTouchToggle.checked));
  updateSceneTouchFrames();
  if (previewTouchToggle.checked && view.model && !sceneTouchBoxes().length) showAppNotice("当前模型没有可显示的触控框。");
};
