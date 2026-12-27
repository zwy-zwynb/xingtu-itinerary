const STORAGE_KEY = "xingtu.trips.v1";
const SETTINGS_KEY = "xingtu.settings.v1";
const UPDATE_REPO_KEY = "xingtu.update.repo.v1";
const DEFAULT_UPDATE_REPO = "zwy-zwynb/xingtu-itinerary";

const categories = {
  work: { label: "工作", icon: "i-briefcase" },
  personal: { label: "生活", icon: "i-spark" },
  travel: { label: "出行", icon: "i-plane" },
  health: { label: "健康", icon: "i-heart" }
};

const reminderLabels = {
  "-1": "不提醒",
  "0": "准时提醒",
  "5": "提前 5 分钟",
  "10": "提前 10 分钟",
  "30": "提前 30 分钟",
  "60": "提前 1 小时",
  "120": "提前 2 小时"
};

const state = {
  trips: [],
  settings: { sound: true },
  view: "today",
  query: "",
  editingId: null,
  reminderQueue: [],
  activeReminderId: null,
  activeReminderDate: null,
  testReminder: null,
  toastTimer: null
};

const $ = (selector) => document.querySelector(selector);
const $$ = (selector) => [...document.querySelectorAll(selector)];

function isNativeApp() {
  return Boolean(window.XingtuNative);
}

function syncNativeReminders() {
  if (!isNativeApp()) return;
  const now = Date.now();
  const today = toDateKey();
  const reminders = [];

  state.trips.forEach((trip) => {
    const reminderMinutes = Number(trip.reminderMinutes);
    if (reminderMinutes === -1) return;
    const title = trip.title;
    const body = [trip.time, trip.location, trip.note].filter(Boolean).join(" · ");

    if (trip.repeat === "daily") {
      const [hour, minute] = trip.time.split(":").map(Number);
      const tomorrowDate = new Date();
      tomorrowDate.setDate(tomorrowDate.getDate() + 1);
      const completedToday = isTripCompleted(trip, today);
      const baseDate = trip.date > today ? trip.date : (completedToday ? toDateKey(tomorrowDate) : today);
      reminders.push({
        id: trip.id,
        title,
        body,
        triggerAt: tripDateOn(trip, trip.date > today ? trip.date : today).getTime() - reminderMinutes * 60000,
        repeatDaily: true,
        startDate: baseDate,
        hour,
        minute,
        reminderMinutes
      });
      if (trip.snoozeDate === today && trip.snoozedUntil > now) {
        reminders.push({
          id: `${trip.id}:snooze:${today}`,
          tripId: trip.id,
          title,
          body,
          triggerAt: trip.snoozedUntil
        });
      }
      return;
    }

    if (trip.completed) return;
    const triggerAt = trip.snoozedUntil || tripDate(trip).getTime() - reminderMinutes * 60000;
    if (triggerAt > now) reminders.push({ id: trip.id, title, body, triggerAt });
  });

  window.XingtuNative.syncReminders(JSON.stringify(reminders));
}

function pad(value) {
  return String(value).padStart(2, "0");
}

function toDateKey(date = new Date()) {
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`;
}

function fromDateKey(key) {
  const [year, month, day] = key.split("-").map(Number);
  return new Date(year, month - 1, day);
}

function tripDate(trip) {
  return new Date(`${trip.date}T${trip.time}:00`);
}

function tripDateOn(trip, dateKey) {
  return new Date(`${dateKey}T${trip.time}:00`);
}

function occurrenceDate(trip) {
  const today = toDateKey();
  return trip.repeat === "daily" && trip.date < today ? today : trip.date;
}

function isTripCompleted(trip, dateKey = occurrenceDate(trip)) {
  return trip.repeat === "daily" ? (trip.completedDates || []).includes(dateKey) : Boolean(trip.completed);
}

function isTripReminded(trip, dateKey = occurrenceDate(trip)) {
  return trip.repeat === "daily" ? (trip.remindedDates || []).includes(dateKey) : Boolean(trip.reminded);
}

function setTripCompleted(trip, dateKey, completed) {
  if (trip.repeat === "daily") {
    const dates = new Set(trip.completedDates || []);
    if (completed) dates.add(dateKey);
    else dates.delete(dateKey);
    trip.completedDates = [...dates];
  } else {
    trip.completed = completed;
    trip.completedAt = completed ? Date.now() : null;
  }
}

function setTripReminded(trip, dateKey, reminded) {
  if (trip.repeat === "daily") {
    const dates = new Set(trip.remindedDates || []);
    if (reminded) dates.add(dateKey);
    else dates.delete(dateKey);
    trip.remindedDates = [...dates];
  } else {
    trip.reminded = reminded;
  }
}

function formatTime(trip) {
  return trip.time;
}

function formatFullDate(date) {
  return new Intl.DateTimeFormat("zh-CN", {
    month: "long",
    day: "numeric",
    weekday: "long"
  }).format(date);
}

function relativeDateLabel(key) {
  const today = toDateKey();
  if (key === today) return "今天";
  const tomorrow = new Date();
  tomorrow.setDate(tomorrow.getDate() + 1);
  if (key === toDateKey(tomorrow)) return "明天";
  const date = fromDateKey(key);
  const sameYear = date.getFullYear() === new Date().getFullYear();
  return new Intl.DateTimeFormat("zh-CN", {
    month: "numeric",
    day: "numeric",
    ...(sameYear ? {} : { year: "numeric" })
  }).format(date);
}

function escapeHtml(value = "") {
  return String(value).replace(/[&<>'"]/g, (character) => ({
    "&": "&amp;",
    "<": "&lt;",
    ">": "&gt;",
    "'": "&#39;",
    '"': "&quot;"
  })[character]);
}

function formatDuration(ms) {
  const totalMinutes = Math.max(1, Math.floor(ms / 60000));
  const days = Math.floor(totalMinutes / 1440);
  const hours = Math.floor((totalMinutes % 1440) / 60);
  const minutes = totalMinutes % 60;
  if (days > 0) return `${days} 天${hours ? ` ${hours} 小时` : ""}`;
  if (hours > 0) return `${hours} 小时${minutes ? ` ${minutes} 分钟` : ""}`;
  return `${minutes} 分钟`;
}

function reminderStatusText(trip, dateKey, now = Date.now()) {
  const scheduled = tripDateOn(trip, dateKey).getTime();
  if (now > scheduled + 60000) return `已超时 ${formatDuration(now - scheduled)}`;
  if (now >= scheduled) return "已到开始时间";
  return "现在可以准备了";
}

function makeId() {
  return window.crypto?.randomUUID?.() || `trip-${Date.now()}-${Math.random().toString(16).slice(2)}`;
}

function isValidDateKey(value) {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(value)) return false;
  const date = fromDateKey(value);
  return !Number.isNaN(date.getTime())
    && date.getFullYear() === Number(value.slice(0, 4))
    && date.getMonth() + 1 === Number(value.slice(5, 7))
    && date.getDate() === Number(value.slice(8, 10));
}

function isValidTimeValue(value) {
  return /^([01]\d|2[0-3]):[0-5]\d$/.test(value);
}

function uniqueDateKeys(list) {
  if (!Array.isArray(list)) return [];
  return [...new Set(list.filter((item) => typeof item === "string" && isValidDateKey(item)))];
}

function normalizeTrip(raw) {
  if (!raw || typeof raw !== "object") return null;
  const title = String(raw.title ?? "").trim().slice(0, 60);
  const date = String(raw.date ?? "").trim();
  const time = String(raw.time ?? "").trim();
  if (!title || !isValidDateKey(date) || !isValidTimeValue(time)) return null;
  const category = categories[raw.category] ? raw.category : "personal";
  let reminderMinutes = Number(raw.reminderMinutes);
  if (!Number.isFinite(reminderMinutes)) reminderMinutes = 10;
  reminderMinutes = Math.round(Math.max(-1, Math.min(1440, reminderMinutes)));
  const repeat = raw.repeat === "daily" ? "daily" : "none";
  const completed = repeat === "daily" ? false : Boolean(raw.completed);
  const createdAt = Number.isFinite(Number(raw.createdAt)) ? Number(raw.createdAt) : Date.now();
  const snoozedUntil = Number.isFinite(Number(raw.snoozedUntil)) && Number(raw.snoozedUntil) > 0 ? Number(raw.snoozedUntil) : null;
  const snoozeDate = typeof raw.snoozeDate === "string" && isValidDateKey(raw.snoozeDate) ? raw.snoozeDate : null;
  return {
    id: typeof raw.id === "string" && raw.id ? raw.id : makeId(),
    title,
    date,
    time,
    location: String(raw.location ?? "").trim().slice(0, 80),
    note: String(raw.note ?? "").trim().slice(0, 300),
    category,
    reminderMinutes,
    repeat,
    completed,
    completedAt: completed && Number.isFinite(Number(raw.completedAt)) ? Number(raw.completedAt) : null,
    completedDates: repeat === "daily" ? uniqueDateKeys(raw.completedDates) : [],
    reminded: repeat === "daily" ? false : Boolean(raw.reminded),
    remindedDates: repeat === "daily" ? uniqueDateKeys(raw.remindedDates) : [],
    snoozedUntil,
    snoozeDate: snoozedUntil ? snoozeDate : null,
    createdAt
  };
}

function normalizeTripList(list) {
  const seen = new Set();
  const result = [];
  (Array.isArray(list) ? list : []).forEach((item) => {
    const trip = normalizeTrip(item);
    if (!trip) return;
    let id = trip.id;
    while (seen.has(id)) id = makeId();
    trip.id = id;
    seen.add(id);
    result.push(trip);
  });
  return result;
}

function seedTrips() {
  const makeSeed = (offsetMinutes, title, location, note, category, reminderMinutes) => {
    const start = new Date(Date.now() + offsetMinutes * 60 * 1000);
    start.setSeconds(0, 0);
    return {
      id: makeId(),
      title,
      date: toDateKey(start),
      time: `${pad(start.getHours())}:${pad(start.getMinutes())}`,
      location,
      note,
      category,
      reminderMinutes,
      repeat: "none",
      completed: false,
      completedDates: [],
      reminded: false,
      remindedDates: [],
      snoozedUntil: null,
      snoozeDate: null,
      createdAt: Date.now()
    };
  };

  return [
    makeSeed(120, "整理本周工作计划", "书桌", "列出三件最重要的事，先完成最需要专注的一项。", "work", 10),
    makeSeed(300, "出门散步，放松一下", "附近公园", "带上一瓶水，顺便听听喜欢的播客。", "health", 10),
    makeSeed(480, "和家人吃晚饭", "", "记得提前问问想吃什么。", "personal", 30)
  ];
}

function loadData() {
  try {
    const storedTrips = localStorage.getItem(STORAGE_KEY);
    if (storedTrips) {
      const parsedTrips = JSON.parse(storedTrips);
      state.trips = Array.isArray(parsedTrips) ? normalizeTripList(parsedTrips) : seedTrips();
    } else {
      state.trips = seedTrips();
    }
  } catch {
    state.trips = seedTrips();
  }
  // 设置项损坏时只回退默认设置，绝不影响已保存的行程。
  try {
    const storedSettings = localStorage.getItem(SETTINGS_KEY);
    if (storedSettings) {
      const parsedSettings = JSON.parse(storedSettings);
      if (parsedSettings && typeof parsedSettings === "object" && !Array.isArray(parsedSettings)) {
        state.settings = { ...state.settings, ...parsedSettings, sound: parsedSettings.sound !== false };
      }
    }
  } catch {
    state.settings = { sound: true };
  }
}

function saveTrips() {
  try {
    localStorage.setItem(STORAGE_KEY, JSON.stringify(state.trips));
  } catch {
    showToast("保存失败，请检查浏览器存储空间");
  }
  syncNativeReminders();
}

function saveSettings() {
  try {
    localStorage.setItem(SETTINGS_KEY, JSON.stringify(state.settings));
  } catch {
    showToast("设置保存失败");
  }
}

function icon(name, className = "") {
  return `<svg${className ? ` class="${className}"` : ""} aria-hidden="true"><use href="#${name}"/></svg>`;
}

function renderHeader() {
  const now = new Date();
  $("#headerDate").textContent = formatFullDate(now);
}

function renderOverview() {
  const today = toDateKey();
  const todayTrips = state.trips.filter((trip) => trip.date === today || (trip.repeat === "daily" && trip.date <= today));
  const completed = todayTrips.filter((trip) => isTripCompleted(trip, today)).length;
  const percent = todayTrips.length ? Math.round((completed / todayTrips.length) * 100) : 0;
  const remaining = todayTrips.length - completed;
  const now = Date.now();
  const nextTrip = todayTrips
    .filter((trip) => !isTripCompleted(trip, today))
    .sort((a, b) => tripDateOn(a, today) - tripDateOn(b, today))[0];

  $("#todaySummary").textContent = remaining ? `今天还有 ${remaining} 项安排` : todayTrips.length ? "今天的安排都完成了" : "今天暂无安排";
  if (nextTrip) {
    const diff = tripDateOn(nextTrip, today).getTime() - now;
    if (diff < -60000) {
      $("#nextTripText").textContent = `已超时 · ${nextTrip.time} ${nextTrip.title}`;
      $("#nextTripText").title = `已超时 ${formatDuration(-diff)}`;
    } else if (diff <= 0) {
      $("#nextTripText").textContent = `即将开始 · ${nextTrip.time} ${nextTrip.title}`;
      $("#nextTripText").title = "已到开始时间";
    } else {
      const minutes = Math.max(1, Math.round(diff / 60000));
      const timeText = minutes < 60 ? `${minutes} 分钟后` : `${Math.floor(minutes / 60)} 小时后`;
      $("#nextTripText").textContent = `下一站 · ${nextTrip.time} ${nextTrip.title}`;
      $("#nextTripText").title = `${timeText}开始`;
    }
  } else if (todayTrips.length && completed === todayTrips.length) {
    $("#nextTripText").textContent = "做得很好，留一点时间给自己。";
  } else {
    $("#nextTripText").textContent = "给自己留一点自由时间吧";
  }
  $("#progressPercent").textContent = `${percent}%`;
  $("#progressRing").style.setProperty("--progress", `${percent * 3.6}deg`);
}

function visibleTrips() {
  const today = toDateKey();
  const query = state.query.trim().toLowerCase();
  return state.trips
    .filter((trip) => {
      if (state.view === "today" && trip.date !== today && !(trip.repeat === "daily" && trip.date <= today)) return false;
      if (state.view === "completed" && !isTripCompleted(trip, today)) return false;
      if (state.view === "all" && trip.repeat !== "daily" && trip.completed) return false;
      if (query) {
        const categoryLabel = (categories[trip.category] || categories.personal).label;
        const haystack = `${trip.title} ${trip.location || ""} ${trip.note || ""} ${categoryLabel}`.toLowerCase();
        if (!haystack.includes(query)) return false;
      }
      return true;
    })
    .sort((a, b) => {
      const aCompleted = isTripCompleted(a, state.view === "today" ? today : occurrenceDate(a));
      const bCompleted = isTripCompleted(b, state.view === "today" ? today : occurrenceDate(b));
      if (aCompleted !== bCompleted) return aCompleted ? 1 : -1;
      const dateDifference = tripDateOn(a, occurrenceDate(a)) - tripDateOn(b, occurrenceDate(b));
      return dateDifference || (b.createdAt || 0) - (a.createdAt || 0);
    });
}

function tripCard(trip, index) {
  const category = categories[trip.category] || categories.personal;
  const dateKey = state.view === "today" ? toDateKey() : occurrenceDate(trip);
  const date = fromDateKey(dateKey);
  const isDaily = trip.repeat === "daily";
  const completed = isTripCompleted(trip, dateKey);
  const dateLabel = isDaily ? "每天" : relativeDateLabel(dateKey);
  const timeSubLabel = isDaily ? "每天" : dateKey === toDateKey() ? "今天" : `${date.getMonth() + 1}/${date.getDate()}`;
  const reminder = Number(trip.reminderMinutes);
  const reminderText = reminder === -1 ? "无提醒" : reminderLabels[String(reminder)] || "已设置提醒";

  return `
    <article class="trip-card${completed ? " completed" : ""}" data-id="${trip.id}" style="animation-delay:${Math.min(index * 35, 180)}ms">
      <div class="trip-time">
        <strong>${escapeHtml(formatTime(trip))}</strong>
        <span>${escapeHtml(timeSubLabel)}</span>
      </div>
      <div class="trip-main">
        <div class="trip-title-row">
          <h3 class="trip-title">${escapeHtml(trip.title)}</h3>
          <div class="trip-menu">
            <button class="card-action" type="button" data-action="edit" aria-label="编辑 ${escapeHtml(trip.title)}">${icon("i-edit")}</button>
            <button class="card-action delete" type="button" data-action="delete" aria-label="删除 ${escapeHtml(trip.title)}">${icon("i-trash")}</button>
          </div>
        </div>
        <div class="trip-meta">
          <span class="meta-item">${icon("i-calendar")}${escapeHtml(dateLabel)}</span>
          ${trip.location ? `<span class="meta-item">${icon("i-pin")}${escapeHtml(trip.location)}</span>` : ""}
          <span class="meta-item">${icon("i-bell")}${escapeHtml(reminderText)}</span>
        </div>
        ${trip.note ? `<p class="trip-note">${escapeHtml(trip.note)}</p>` : ""}
        <div class="trip-footer">
          <span class="category-chip category-${escapeHtml(trip.category)}">${icon(category.icon)}${escapeHtml(category.label)}</span>
          <button class="complete-button" type="button" data-action="toggle" data-occurrence="${escapeHtml(dateKey)}">
            ${icon("i-check-circle")}
            ${completed ? "恢复" : "完成"}
          </button>
        </div>
      </div>
    </article>
  `;
}

function renderList() {
  const trips = visibleTrips();
  const titles = { today: "接下来的安排", all: "全部待办行程", completed: "已完成的行程" };
  const subtitles = {
    today: "专注今天，把每一步安排好",
    all: "未来的计划，都在这里",
    completed: "每一件完成的小事，都值得记录"
  };
  $("#listTitle").textContent = titles[state.view];
  $("#listSubtitle").textContent = state.query ? `搜索“${state.query}”的结果` : subtitles[state.view];
  $("#tripCount").textContent = `${trips.length} 项`;
  $("#searchBox").hidden = false;
  $("#tripList").innerHTML = trips.map(tripCard).join("");
  $("#emptyState").hidden = trips.length > 0;
  const listSection = $(".list-section");
  if (listSection) listSection.classList.toggle("is-empty", trips.length === 0 && !state.query);

  if (!trips.length) {
    if (state.query) {
      $("#emptyTitle").textContent = "没有找到相关行程";
      $("#emptyText").textContent = "换个关键词试试，或者添加一项新行程。";
    } else if (state.view === "completed") {
      $("#emptyTitle").textContent = "还没有完成的行程";
      $("#emptyText").textContent = "完成一项行程后，它会出现在这里。";
    } else if (state.view === "all") {
      $("#emptyTitle").textContent = "未来还没有安排";
      $("#emptyText").textContent = "把计划放进来，到时候就不会忘记。";
    } else {
      $("#emptyTitle").textContent = "今天还没有行程";
      $("#emptyText").textContent = "点击下方按钮，添加你的第一项安排。";
    }
  }
}

function render() {
  renderHeader();
  renderOverview();
  renderList();
  $$(".nav-item").forEach((button) => {
    button.classList.toggle("active", button.dataset.view === state.view);
  });
  updateNotificationUI();
  updateDataSummary();
}

function dateKeyWithOffset(offset) {
  const date = new Date();
  date.setDate(date.getDate() + Number(offset));
  return toDateKey(date);
}

function highlightDateChips() {
  const value = $("#dateInput").value;
  $$(".date-chip").forEach((chip) => {
    chip.classList.toggle("active", value === dateKeyWithOffset(chip.dataset.dayOffset));
  });
}

function setView(view) {
  state.view = view;
  state.query = "";
  $("#searchInput").value = "";
  render();
  $(".main-content").scrollTo({ top: 0, behavior: "smooth" });
}

function openForm(trip = null) {
  state.editingId = trip?.id || null;
  $("#tripForm").reset();
  $("#formTitle").textContent = trip ? "编辑行程" : "添加行程";
  $("#titleInput").value = trip?.title || "";
  const defaultTime = new Date(Date.now() + 60 * 60 * 1000);
  defaultTime.setMinutes(0, 0, 0);
  // 默认时间太近时顺延一小时，避免默认“提前 10 分钟”的提醒时间已经过去
  if (!trip && defaultTime.getTime() - Date.now() < 20 * 60 * 1000) {
    defaultTime.setHours(defaultTime.getHours() + 1);
  }
  $("#dateInput").value = trip?.date || toDateKey(defaultTime);
  $("#timeInput").value = trip?.time || `${pad(defaultTime.getHours())}:${pad(defaultTime.getMinutes())}`;
  highlightDateChips();
  $("#locationInput").value = trip?.location || "";
  $("#noteInput").value = trip?.note || "";
  $("#reminderInput").value = String(trip?.reminderMinutes ?? 10);
  $("#repeatInput").value = trip?.repeat || "none";
  const category = trip?.category || "work";
  const radio = $(`input[name="category"][value="${category}"]`);
  if (radio) radio.checked = true;
  $("#tripModal").hidden = false;
  document.body.classList.add("modal-open");
  const sheet = $(".trip-sheet");
  if (sheet) sheet.scrollTop = 0;
  setTimeout(() => $("#titleInput").focus(), 120);
}

function closeForm() {
  $("#tripModal").hidden = true;
  document.body.classList.remove("modal-open");
  state.editingId = null;
}

function handleSubmit(event) {
  event.preventDefault();
  const title = $("#titleInput").value.trim();
  const date = $("#dateInput").value;
  const time = $("#timeInput").value;
  if (!title || !date || !time) {
    if (!title) {
      showToast("请填写行程标题");
      const sheet = $(".trip-sheet");
      if (sheet) sheet.scrollTo({ top: 0, behavior: "smooth" });
      setTimeout(() => $("#titleInput").focus(), 180);
    } else {
      showToast("请填写行程日期和时间");
    }
    return;
  }

  const category = $('input[name="category"]:checked')?.value || "personal";
  const reminderMinutes = Number($("#reminderInput").value);
  const repeat = $("#repeatInput").value === "daily" ? "daily" : "none";
  const values = {
    title,
    date,
    time,
    location: $("#locationInput").value.trim(),
    note: $("#noteInput").value.trim(),
    category,
    reminderMinutes,
    repeat
  };

  if (state.editingId) {
    const trip = state.trips.find((item) => item.id === state.editingId);
    if (trip) {
      const today = toDateKey();
      const keptCompletedDates = repeat === "daily" && Array.isArray(trip.completedDates) ? trip.completedDates : [];
      // 编辑重复行程时保留过去日期的已提醒记录，避免补弹历史提醒；今天和未来重新按新时间计算。
      const keptRemindedDates = repeat === "daily" && Array.isArray(trip.remindedDates)
        ? trip.remindedDates.filter((key) => key < today)
        : [];
      Object.assign(trip, values, {
        completed: repeat === "daily" ? false : trip.completed,
        completedDates: keptCompletedDates,
        reminded: false,
        remindedDates: keptRemindedDates,
        snoozedUntil: null,
        snoozeDate: null
      });
    }
    showToast("行程已更新");
  } else {
    state.trips.push({
      id: makeId(),
      ...values,
      completed: false,
      completedDates: [],
      reminded: false,
      remindedDates: [],
      snoozedUntil: null,
      snoozeDate: null,
      createdAt: Date.now()
    });
    showToast("行程已添加");
  }

  saveTrips();
  closeForm();
  render();

  if (reminderMinutes >= 0 && isNativeApp()) {
    const native = window.XingtuNative;
    let notificationsOn = true;
    try {
      notificationsOn = native.areNotificationsEnabled();
    } catch {
      notificationsOn = true;
    }
    if (!notificationsOn) {
      const sdk = typeof native.getAndroidSdk === "function" ? Number(native.getAndroidSdk()) : 0;
      if (sdk >= 33 && !localStorage.getItem("xingtu.notif.autoAsked")) {
        localStorage.setItem("xingtu.notif.autoAsked", "1");
        showToast("请允许系统通知，到点才能提醒你", 3600);
        requestNotificationPermission();
      } else {
        showToast("行程已保存，但系统通知未开启，到点无法提醒", 3600);
      }
    }
  }
}

function toggleTrip(id, dateKey) {
  const trip = state.trips.find((item) => item.id === id);
  if (!trip) return;
  const targetDate = dateKey || occurrenceDate(trip);
  const completed = !isTripCompleted(trip, targetDate);
  setTripCompleted(trip, targetDate, completed);
  if (!completed) {
    setTripReminded(trip, targetDate, false);
    trip.snoozedUntil = null;
    trip.snoozeDate = null;
  }
  saveTrips();
  render();
  showToast(completed ? "已完成，做得真好" : "已恢复为待办");
}

function deleteTrip(id) {
  const trip = state.trips.find((item) => item.id === id);
  if (!trip) return;
  if (!window.confirm(`确定删除“${trip.title}”吗？`)) return;
  state.trips = state.trips.filter((item) => item.id !== id);
  saveTrips();
  render();
  showToast("行程已删除");
}

function showToast(message, duration = 2400) {
  const toast = $("#toast");
  toast.textContent = message;
  toast.classList.add("show");
  clearTimeout(state.toastTimer);
  state.toastTimer = setTimeout(() => toast.classList.remove("show"), duration);
}

function openSettings() {
  updateNotificationUI();
  updateUpdateUI();
  updateDataSummary();
  $("#settingsModal").hidden = false;
  document.body.classList.add("modal-open");
  const sheet = $("#settingsModal .bottom-sheet");
  if (sheet) sheet.scrollTop = 0;
}

function updateDataSummary() {
  const summary = $("#dataSummary");
  if (!summary) return;
  const total = state.trips.length;
  const completed = state.trips.filter((trip) => isTripCompleted(trip, occurrenceDate(trip))).length;
  summary.textContent = total ? `当前共 ${total} 项行程，已完成 ${completed} 项` : "当前还没有行程";
}

function closeSettings() {
  $("#settingsModal").hidden = true;
  document.body.classList.remove("modal-open");
}

function updateNotificationUI() {
  const button = $("#notificationButton");
  const status = $("#notificationStatus");
  const footnote = $(".reminder-footnote");
  const banner = $("#notifyBanner");
  const bannerText = $("#notifyBannerText");
  if (banner) banner.hidden = true;

  if (isNativeApp()) {
    const native = window.XingtuNative;
    const enabled = native.areNotificationsEnabled();
    const exactOk = typeof native.canScheduleExactAlarms !== "function" || native.canScheduleExactAlarms();
    const fullScreenOk = typeof native.canUseFullScreenIntent !== "function" || native.canUseFullScreenIntent();
    footnote.textContent = "锁屏或熄屏时全屏弹出；亮屏时顶部横幅提醒，点按通知回到本页。完成或稍后提醒后才能关闭";
    let bannerMessage = "";
    if (!enabled) {
      status.textContent = "已被系统关闭，到点将无法提醒";
      button.textContent = "去开启";
      button.disabled = false;
      bannerMessage = "系统通知未开启，到点无法提醒";
    } else if (!exactOk) {
      status.textContent = "还需要允许「闹钟和提醒」才能准时提醒";
      button.textContent = "去设置";
      button.disabled = false;
      bannerMessage = "还需允许「闹钟和提醒」，才能准时提醒";
    } else if (!fullScreenOk) {
      status.textContent = "还需要允许「全屏通知」才能在锁屏时全屏弹窗";
      button.textContent = "去设置";
      button.disabled = false;
      bannerMessage = "还需允许「全屏通知」，才能在锁屏时全屏弹窗";
    } else {
      status.textContent = "已开启：锁屏时全屏弹出，亮屏时顶部横幅提醒";
      button.textContent = "已开启";
      button.disabled = true;
    }
    if (banner) banner.hidden = !bannerMessage;
    if (bannerText) bannerText.textContent = bannerMessage;
    return;
  }

  const supported = "Notification" in window;
  const permission = supported ? Notification.permission : "unsupported";
  if (!supported) {
    status.textContent = "当前浏览器不支持系统通知";
    button.textContent = "不可用";
    button.disabled = true;
  } else if (permission === "granted") {
    status.textContent = "已允许，应用开启时可发送系统通知";
    button.textContent = "已开启";
    button.disabled = true;
  } else if (permission === "denied") {
    status.textContent = "已被浏览器阻止，请在网站设置中允许";
    button.textContent = "已阻止";
    button.disabled = true;
  } else {
    status.textContent = "开启后可同时显示系统通知";
    button.textContent = "开启";
    button.disabled = false;
  }
}

async function requestNotificationPermission() {
  if (isNativeApp()) {
    const native = window.XingtuNative;
    if (!native.areNotificationsEnabled()) {
      if (typeof native.requestNotificationPermission === "function") {
        native.requestNotificationPermission();
        setTimeout(updateNotificationUI, 1000);
        setTimeout(updateNotificationUI, 2500);
      } else {
        native.openNotificationSettings();
        showToast("请在系统设置中允许星途发送通知");
      }
      return;
    }
    if (typeof native.canScheduleExactAlarms === "function" && !native.canScheduleExactAlarms()) {
      native.openExactAlarmSettings();
      showToast("请允许星途使用精确闹钟");
      return;
    }
    if (typeof native.canUseFullScreenIntent === "function" && !native.canUseFullScreenIntent()) {
      native.openFullScreenIntentSettings();
      showToast("请允许星途显示全屏通知");
      return;
    }
    return;
  }
  if (!("Notification" in window)) {
    showToast("当前浏览器不支持系统通知");
    return;
  }
  try {
    const permission = await Notification.requestPermission();
    updateNotificationUI();
    showToast(permission === "granted" ? "系统通知已开启" : "未获得通知权限，应用内弹窗仍可使用");
  } catch {
    showToast("无法开启通知，请检查浏览器设置");
  }
}

function configuredUpdateRepo() {
  return (localStorage.getItem(UPDATE_REPO_KEY) || "").trim() || DEFAULT_UPDATE_REPO;
}

function updateUpdateUI() {
  const input = $("#updateRepoInput");
  const status = $("#updateStatus");
  const button = $("#checkUpdateButton");
  input.value = configuredUpdateRepo();
  status.classList.remove("error");

  if (!isNativeApp()) {
    status.textContent = "Android 安装包支持自动检查更新与国内加速下载";
    input.disabled = true;
    button.disabled = true;
    return;
  }

  input.disabled = false;
  button.disabled = false;
  const version = typeof window.XingtuNative.getAppVersion === "function"
    ? window.XingtuNative.getAppVersion()
    : "未知";
  status.textContent = `当前版本 ${version} · 每次打开自动检查，更新走国内加速线路`;
}

function saveUpdateRepository() {
  localStorage.setItem(UPDATE_REPO_KEY, $("#updateRepoInput").value.trim());
}

let pendingUpdateCheckMode = "manual";
let deferredAutoUpdate = null;

function flushDeferredAutoUpdate() {
  if (!deferredAutoUpdate) return;
  if (state.activeReminderId || state.reminderQueue.length || !$("#reminderModal").hidden) return;
  const result = deferredAutoUpdate;
  deferredAutoUpdate = null;
  handleUpdateResult(result, "auto");
}

function handleUpdateResult(result, mode) {
  const status = $("#updateStatus");
  const button = $("#checkUpdateButton");
  if (button) button.disabled = false;
  if (!status) return;
  if (result.status === "error") {
    if (mode === "manual") {
      status.textContent = result.message || "检查更新失败";
      status.classList.add("error");
    }
    return;
  }
  if (result.status === "current") {
    if (mode === "manual") {
      status.textContent = `当前已是最新版本 ${result.version}`;
      status.classList.remove("error");
      showToast("当前已是最新版本");
    }
    return;
  }
  if (result.status !== "update") return;

  status.textContent = `发现新版本 ${result.version}`;
  status.classList.remove("error");
  if (mode === "auto" && sessionStorage.getItem("xingtu.updatePrompted") === result.version) return;
  if (mode === "auto" && (state.activeReminderId || state.reminderQueue.length || !$("#reminderModal").hidden)) {
    deferredAutoUpdate = result;
    return;
  }
  const notes = result.notes || "修复问题并提升稳定性";
  const confirmed = window.confirm(`发现新版本 ${result.version}\n\n${notes}\n\n是否下载并安装？`);
  if (!confirmed) return;
  if (mode === "auto") sessionStorage.setItem("xingtu.updatePrompted", result.version);

  try {
    const download = JSON.parse(window.XingtuNative.downloadUpdate(result.url, result.version, result.sha256 || ""));
    if (download.status === "error") {
      status.textContent = download.message || "下载失败";
      status.classList.add("error");
      return;
    }
    status.textContent = "正在通过国内加速线路下载更新…";
    showToast("正在下载更新（自动选择最快线路）");
  } catch {
    status.textContent = "下载更新失败，请稍后再试";
    status.classList.add("error");
  }
}

window.xingtuOnUpdatePermissionNeeded = function () {
  const status = $("#updateStatus");
  if (status) {
    status.classList.remove("error");
    status.textContent = "更新已下载。请在系统设置中允许「星途」安装未知应用，返回后会自动继续安装。";
  }
  showToast("请在系统设置中允许星途安装未知应用", 3600);
};

window.xingtuOnUpdateDownloaded = function (version) {
  const status = $("#updateStatus");
  if (status) {
    status.classList.remove("error");
    status.textContent = `更新 ${version} 已下载，正在打开系统安装器…`;
  }
};

window.xingtuOnUpdateDownloadError = function (message) {
  const status = $("#updateStatus");
  if (status) {
    status.textContent = message || "更新下载失败，请稍后再试";
    status.classList.add("error");
  }
};

window.xingtuOnUpdateResult = function (payload) {
  let result;
  try {
    result = typeof payload === "string" ? JSON.parse(payload) : payload;
  } catch {
    result = { status: "error", message: "检查更新失败" };
  }
  const mode = pendingUpdateCheckMode;
  pendingUpdateCheckMode = "manual";
  handleUpdateResult(result, mode);
};

function checkForUpdates(silent = false) {
  if (!isNativeApp()) {
    if (!silent) showToast("请使用 Android 安装包检查更新");
    return;
  }
  const repository = configuredUpdateRepo();
  const status = $("#updateStatus");
  const button = $("#checkUpdateButton");
  if (!/^[A-Za-z0-9_.-]+\/[A-Za-z0-9_.-]+$/.test(repository)) {
    if (status) {
      status.textContent = "请先填写 GitHub 仓库地址，例如：username/xingtu-itinerary";
      status.classList.add("error");
    }
    if (!silent) showToast("请先填写 GitHub 更新仓库");
    return;
  }
  if (typeof window.XingtuNative.checkForUpdatesAsync !== "function" || typeof window.XingtuNative.downloadUpdate !== "function") {
    if (!silent) showToast("当前安装包不支持在线更新，请下载最新版 APK");
    return;
  }

  pendingUpdateCheckMode = silent ? "auto" : "manual";
  if (!silent && button) button.disabled = true;
  if (!silent && status) {
    status.classList.remove("error");
    status.textContent = "正在检查更新（自动选择最快线路）…";
  }
  try {
    window.XingtuNative.checkForUpdatesAsync(repository);
  } catch {
    if (button) button.disabled = false;
    if (status && !silent) {
      status.textContent = "检查更新失败，请稍后再试";
      status.classList.add("error");
    }
  }
}

function playReminderSound() {
  if (!state.settings.sound) return;
  try {
    const AudioContext = window.AudioContext || window.webkitAudioContext;
    if (!AudioContext) return;
    const context = new AudioContext();
    const oscillator = context.createOscillator();
    const gain = context.createGain();
    oscillator.type = "sine";
    oscillator.frequency.setValueAtTime(660, context.currentTime);
    oscillator.frequency.setValueAtTime(880, context.currentTime + 0.13);
    gain.gain.setValueAtTime(0.0001, context.currentTime);
    gain.gain.exponentialRampToValueAtTime(0.12, context.currentTime + 0.02);
    gain.gain.exponentialRampToValueAtTime(0.0001, context.currentTime + 0.38);
    oscillator.connect(gain);
    gain.connect(context.destination);
    oscillator.start();
    oscillator.stop(context.currentTime + 0.4);
    oscillator.onended = () => context.close();
  } catch {
    // Audio is optional; the visual reminder still works.
  }
}

function sendSystemNotification(trip) {
  if (isNativeApp()) return;
  if (!("Notification" in window) || Notification.permission !== "granted") return;
  try {
    const notification = new Notification(trip.title, {
      body: [trip.time, trip.location, trip.note].filter(Boolean).join(" · "),
      icon: "icons/icon-192.png",
      badge: "icons/icon-192.png",
      tag: trip.id,
      requireInteraction: true
    });
    notification.onclick = () => {
      window.focus();
      notification.close();
    };
  } catch {
    // Some mobile browsers only allow notifications from a service worker.
  }
}

function setNativeReminderActive(active, trip = null) {
  if (!isNativeApp()) return;
  const nativeBridge = window.XingtuNative;
  try {
    if (typeof nativeBridge.setActiveReminder === "function") {
      if (active && trip) {
        const body = [trip.time, trip.location, trip.note].filter(Boolean).join(" · ") || "请打开星途处理行程提醒";
        nativeBridge.setActiveReminder(true, String(trip.id || ""), String(trip.title || "行程提醒"), body);
      } else {
        nativeBridge.setActiveReminder(false, "", "", "");
      }
      return;
    }
    if (typeof nativeBridge.setReminderActive === "function") {
      nativeBridge.setReminderActive(Boolean(active));
    }
  } catch {
    // Older native shells do not expose this switch.
  }
}

function sortReminderQueue() {
  state.reminderQueue.sort((a, b) => {
    if (a === "test-reminder") return 1;
    if (b === "test-reminder") return -1;
    return ((a && a.dueAt) || 0) - ((b && b.dueAt) || 0);
  });
}

function consumePendingReminder() {
  if (!isNativeApp() || typeof window.XingtuNative.getPendingReminder !== "function") return;
  let pendingId = "";
  try {
    pendingId = window.XingtuNative.getPendingReminder() || "";
  } catch {
    pendingId = "";
  }
  if (!pendingId) return;
  const trip = state.trips.find((item) => item.id === pendingId);
  if (!trip) return;
  const dateKey = trip.repeat === "daily" ? toDateKey() : trip.date;
  if (isTripCompleted(trip, dateKey)) return;
  if (state.activeReminderId === trip.id) return;
  if (state.reminderQueue.some((entry) => entry && entry !== "test-reminder" && entry.id === trip.id)) return;
  setTripReminded(trip, dateKey, true);
  saveTrips();
  state.reminderQueue.push({ id: trip.id, date: dateKey, dueAt: tripDateOn(trip, dateKey).getTime() });
  sortReminderQueue();
  showNextReminder();
}

function checkReminders() {
  consumePendingReminder();
  const now = Date.now();
  const today = toDateKey();
  state.trips.forEach((trip) => {
    if (Number(trip.reminderMinutes) === -1) return;
    const dateKey = trip.repeat === "daily" ? today : trip.date;
    if (trip.repeat === "daily" && trip.date > today) return;
    if (trip.repeat !== "daily" && trip.date < today) return; // 不再补弹早于今天的旧行程提醒
    if (isTripCompleted(trip, dateKey)) return;
    if (isTripReminded(trip, dateKey) && dateKey < today) return;
    if (state.activeReminderId === trip.id) return;
    if (state.reminderQueue.some((entry) => entry && entry !== "test-reminder" && entry.id === trip.id)) return;
    const baseReminderTime = tripDateOn(trip, dateKey).getTime() - Number(trip.reminderMinutes) * 60000;
    const reminderTime = trip.snoozeDate === dateKey && trip.snoozedUntil
      ? trip.snoozedUntil
      : baseReminderTime;
    if (reminderTime <= now) {
      setTripReminded(trip, dateKey, true);
      state.reminderQueue.push({ id: trip.id, date: dateKey, dueAt: tripDateOn(trip, dateKey).getTime() });
    }
  });
  if (state.reminderQueue.length) {
    sortReminderQueue();
    saveTrips();
    showNextReminder();
  }
}

function showNextReminder() {
  if (state.activeReminderId || !state.reminderQueue.length) return;
  const entry = state.reminderQueue.shift();
  const isTest = entry === "test-reminder";
  const id = isTest ? entry : entry.id;
  const dateKey = isTest ? toDateKey() : entry.date;
  const trip = isTest
    ? state.testReminder
    : state.trips.find((item) => item.id === id && !isTripCompleted(item, dateKey));
  if (!trip) {
    showNextReminder();
    return;
  }
  const toast = $("#toast");
  if (toast) {
    clearTimeout(state.toastTimer);
    toast.classList.remove("show");
  }
  state.activeReminderId = trip.id;
  state.activeReminderDate = dateKey;
  const category = categories[trip.category] || categories.personal;
  const statusText = reminderStatusText(trip, dateKey);
  $("#reminderTime").textContent = `${relativeDateLabel(dateKey)} ${trip.time}`;
  $("#reminderTitle").textContent = trip.title;
  $("#reminderDetails").innerHTML = `
    ${trip.location ? `<div class="reminder-detail">${icon("i-pin")}<span>${escapeHtml(trip.location)}</span></div>` : ""}
    ${trip.note ? `<div class="reminder-detail">${icon("i-list")}<span>${escapeHtml(trip.note)}</span></div>` : ""}
    <div class="reminder-detail">${icon(category.icon)}<span>${escapeHtml(category.label)}行程${trip.repeat === "daily" ? " · 每天重复" : ""} · ${escapeHtml(statusText)}</span></div>
  `;
  $("#reminderModal").hidden = false;
  document.body.classList.add("modal-open");
  setNativeReminderActive(true, trip);
  playReminderSound();
  sendSystemNotification(trip);
}

function closeActiveReminder() {
  $("#reminderModal").hidden = true;
  state.activeReminderId = null;
  state.activeReminderDate = null;
  state.testReminder = null;
  document.body.classList.remove("modal-open");
  setNativeReminderActive(false);
  setTimeout(() => {
    showNextReminder();
    setTimeout(flushDeferredAutoUpdate, 300);
  }, 250);
}

function snoozeReminder() {
  if (state.activeReminderId === "test-reminder") {
    closeActiveReminder();
    showToast("测试提醒已关闭");
    return;
  }
  const trip = state.trips.find((item) => item.id === state.activeReminderId);
  if (!trip) return;
  setTripReminded(trip, state.activeReminderDate, false);
  trip.snoozedUntil = Date.now() + 10 * 60 * 1000;
  trip.snoozeDate = state.activeReminderDate;
  saveTrips();
  closeActiveReminder();
  render();
  showToast("已设为 10 分钟后提醒");
}

function completeActiveReminder() {
  if (state.activeReminderId === "test-reminder") {
    closeActiveReminder();
    showToast("测试完成，提醒功能正常");
    return;
  }
  const trip = state.trips.find((item) => item.id === state.activeReminderId);
  if (!trip) return;
  setTripCompleted(trip, state.activeReminderDate, true);
  saveTrips();
  closeActiveReminder();
  render();
  showToast(trip.repeat === "daily" ? "今天已完成，明天还会提醒" : "已完成这项行程");
}

function testReminder() {
  closeSettings();
  state.testReminder = {
    id: "test-reminder",
    title: "这是一条测试提醒",
    date: toDateKey(),
    time: `${pad(new Date().getHours())}:${pad(new Date().getMinutes())}`,
    location: "星途行程管家",
    note: "正式行程到达提醒时间时，会以这样的弹窗告诉你该做什么。",
    category: "personal"
  };
  state.reminderQueue.push("test-reminder");
  showNextReminder();
}

function exportTrips() {
  const now = new Date();
  const data = JSON.stringify({ app: "星途行程管家", version: 1, exportedAt: now.toISOString(), trips: state.trips }, null, 2);
  const filename = `星途行程备份-${toDateKey(now)}-${pad(now.getHours())}${pad(now.getMinutes())}.json`;
  if (isNativeApp() && typeof window.XingtuNative.saveBackup === "function") {
    try {
      const saved = JSON.parse(window.XingtuNative.saveBackup(data, filename));
      if (saved && saved.status === "ok") {
        showToast(`备份已保存到「${saved.location}」`, 3600);
      } else {
        showToast((saved && saved.message) || "导出失败，请稍后再试", 3600);
      }
    } catch {
      showToast("导出失败，请稍后再试", 3200);
    }
    return;
  }
  if (isNativeApp() && typeof window.XingtuNative.shareBackup === "function") {
    try {
      window.XingtuNative.shareBackup(data, filename);
    } catch {
      showToast("导出失败，请稍后再试");
    }
    return;
  }
  const blob = new Blob([data], { type: "application/json" });
  const url = URL.createObjectURL(blob);
  const link = document.createElement("a");
  link.href = url;
  link.download = filename;
  document.body.appendChild(link);
  link.click();
  link.remove();
  URL.revokeObjectURL(url);
  showToast("备份文件已导出");
}

function openImportModal() {
  closeSettings();
  $("#importTextInput").value = "";
  $("#importFileInput").value = "";
  $("#importFileName").textContent = "未选择文件，也可以在下方粘贴备份内容";
  $("#importFileName").classList.remove("has-file");
  setImportHint("导入前会先检查备份内容。合并只补充当前不存在的行程，不会改动已有安排；覆盖会用备份替换当前全部行程。");
  $("#importModal").hidden = false;
  document.body.classList.add("modal-open");
  const sheet = $("#importModal .bottom-sheet");
  if (sheet) sheet.scrollTop = 0;
}

function closeImportModal() {
  $("#importModal").hidden = true;
  document.body.classList.remove("modal-open");
}

function setImportHint(message, isError = false) {
  const hint = $("#importHint");
  if (!hint) return;
  hint.textContent = message;
  hint.classList.toggle("error", Boolean(isError));
}

function handleImportFile(file) {
  if (!file) return;
  const nameEl = $("#importFileName");
  if (file.size > 2 * 1024 * 1024) {
    showToast("备份文件过大，请确认是否选对了文件", 3200);
    return;
  }
  const reader = new FileReader();
  reader.onload = () => {
    $("#importTextInput").value = String(reader.result || "");
    nameEl.textContent = `已选择：${file.name}`;
    nameEl.classList.add("has-file");
    setImportHint("文件已读取，请选择「合并导入」或「覆盖现有」。");
  };
  reader.onerror = () => {
    showToast("读取备份文件失败，请重试", 3200);
  };
  reader.readAsText(file);
}

function parseBackupText(text) {
  const raw = String(text || "").trim();
  if (!raw) return { error: "请先选择备份文件或粘贴备份内容" };
  if (raw.length > 2 * 1024 * 1024) return { error: "备份内容过大，请确认是否选对了文件" };
  let payload;
  try {
    payload = JSON.parse(raw);
  } catch {
    return { error: "备份内容不是有效的 JSON，请检查是否复制完整" };
  }
  const list = Array.isArray(payload) ? payload : payload && Array.isArray(payload.trips) ? payload.trips : null;
  if (!list) return { error: "没有在备份中找到行程数据" };
  const trips = normalizeTripList(list);
  if (!trips.length) return { error: "备份里没有可导入的有效行程" };
  return { trips };
}

function importFromBackup(mode) {
  const parsed = parseBackupText($("#importTextInput").value);
  if (parsed.error) {
    setImportHint(parsed.error, true);
    showToast(parsed.error, 3200);
    return;
  }
  if (mode === "replace") {
    const message = `将用备份中的 ${parsed.trips.length} 项行程覆盖当前的 ${state.trips.length} 项行程，确定继续吗？`;
    if (!window.confirm(message)) return;
    state.trips = parsed.trips;
    saveTrips();
    render();
    closeImportModal();
    showToast(`已从备份恢复 ${parsed.trips.length} 项行程`, 3200);
    return;
  }
  const existingIds = new Set(state.trips.map((trip) => trip.id));
  const additions = parsed.trips.filter((trip) => !existingIds.has(trip.id));
  if (!additions.length) {
    setImportHint("备份中的行程都已存在，没有新增内容。", false);
    showToast("备份中的行程都已存在，无需重复导入", 3200);
    return;
  }
  state.trips = state.trips.concat(additions);
  saveTrips();
  render();
  closeImportModal();
  const skippedDuplicates = parsed.trips.length - additions.length;
  showToast(`已合并导入 ${additions.length} 项行程${skippedDuplicates ? `，跳过 ${skippedDuplicates} 项重复` : ""}`, 3600);
}

function clearCompleted() {
  const count = state.trips.filter((trip) => trip.completed).length;
  if (!count) {
    showToast("暂无已完成的行程");
    return;
  }
  if (!window.confirm(`确定清除 ${count} 项已完成行程吗？此操作无法撤销。`)) return;
  state.trips = state.trips.filter((trip) => !trip.completed);
  saveTrips();
  render();
  showToast("已清除完成的行程");
}

function bindEvents() {
  $$(".nav-item").forEach((button) => button.addEventListener("click", () => setView(button.dataset.view)));
  $("#addButton").addEventListener("click", () => openForm());
  $("#notifyBanner").addEventListener("click", requestNotificationPermission);
  $("#closeFormButton").addEventListener("click", closeForm);
  $("#cancelFormButton").addEventListener("click", closeForm);
  $("#tripForm").addEventListener("submit", handleSubmit);
  $("#settingsButton").addEventListener("click", openSettings);
  $("#closeSettingsButton").addEventListener("click", closeSettings);
  $("#notificationButton").addEventListener("click", requestNotificationPermission);
  $("#updateRepoInput").addEventListener("input", saveUpdateRepository);
  $("#checkUpdateButton").addEventListener("click", () => checkForUpdates());
  $("#soundToggle").addEventListener("click", () => {
    state.settings.sound = !state.settings.sound;
    $("#soundToggle").classList.toggle("active", state.settings.sound);
    $("#soundToggle").setAttribute("aria-checked", String(state.settings.sound));
    saveSettings();
    if (state.settings.sound) playReminderSound();
  });
  $("#testReminderButton").addEventListener("click", testReminder);
  $("#exportButton").addEventListener("click", exportTrips);
  $("#importButton").addEventListener("click", openImportModal);
  $("#closeImportButton").addEventListener("click", closeImportModal);
  $("#importMergeButton").addEventListener("click", () => importFromBackup("merge"));
  $("#importReplaceButton").addEventListener("click", () => importFromBackup("replace"));
  $("#importFileInput").addEventListener("change", (event) => {
    handleImportFile(event.target.files && event.target.files[0]);
  });
  $("#importTextInput").addEventListener("input", () => setImportHint("导入前会先检查备份内容。合并只补充当前不存在的行程，不会改动已有安排；覆盖会用备份替换当前全部行程。"));
  $("#clearCompletedButton").addEventListener("click", clearCompleted);
  $$(".date-chip").forEach((chip) => chip.addEventListener("click", () => {
    $("#dateInput").value = dateKeyWithOffset(chip.dataset.dayOffset);
    highlightDateChips();
  }));
  $("#dateInput").addEventListener("change", highlightDateChips);
  $("#snoozeButton").addEventListener("click", snoozeReminder);
  $("#completeReminderButton").addEventListener("click", completeActiveReminder);
  $("#searchInput").addEventListener("input", (event) => {
    state.query = event.target.value;
    renderList();
  });

  $("#tripList").addEventListener("click", (event) => {
    const button = event.target.closest("[data-action]");
    if (!button) return;
    const card = button.closest("[data-id]");
    if (!card) return;
    const id = card.dataset.id;
    if (button.dataset.action === "edit") openForm(state.trips.find((trip) => trip.id === id));
    if (button.dataset.action === "delete") deleteTrip(id);
    if (button.dataset.action === "toggle") toggleTrip(id, button.dataset.occurrence);
  });

  $$(".modal-backdrop").forEach((backdrop) => {
    backdrop.addEventListener("click", (event) => {
      if (event.target !== backdrop) return;
      if (backdrop.id === "tripModal") closeForm();
      if (backdrop.id === "settingsModal") closeSettings();
      if (backdrop.id === "importModal") closeImportModal();
    });
  });

  document.addEventListener("keydown", (event) => {
    if (event.key !== "Escape") return;
    if (!$("#reminderModal").hidden) return;
    if (!$("#importModal").hidden) {
      closeImportModal();
      return;
    }
    if (!$("#tripModal").hidden) closeForm();
    if (!$("#settingsModal").hidden) closeSettings();
  });

  document.addEventListener("visibilitychange", () => {
    if (!document.hidden) {
      render();
      checkReminders();
      if (!$("#settingsModal").hidden) updateNotificationUI();
    }
  });
}

window.xingtuOnPermissionResult = function () {
  updateNotificationUI();
};

window.xingtuOnReminderIntent = function () {
  checkReminders();
};

window.xingtuHandleBack = function () {
  if (!$("#reminderModal").hidden || state.activeReminderId) return true;
  if (!$("#importModal").hidden) {
    closeImportModal();
    return true;
  }
  if (!$("#tripModal").hidden) {
    closeForm();
    return true;
  }
  if (!$("#settingsModal").hidden) {
    closeSettings();
    return true;
  }
  return false;
};

window.xingtuOnResume = function () {
  updateNotificationUI();
  if (!$("#reminderModal").hidden) return;
  render();
  checkReminders();
  if (!$("#settingsModal").hidden) updateUpdateUI();
  flushDeferredAutoUpdate();
};

function registerServiceWorker() {
  if ("serviceWorker" in navigator && (location.protocol === "https:" || location.hostname === "localhost" || location.hostname === "127.0.0.1")) {
    window.addEventListener("load", () => {
      navigator.serviceWorker.register("sw.js").catch(() => {
        // The app remains usable online without offline caching.
      });
    });
  }
}

function init() {
  loadData();
  $("#soundToggle").classList.toggle("active", state.settings.sound);
  $("#soundToggle").setAttribute("aria-checked", String(state.settings.sound));
  bindEvents();
  render();
  syncNativeReminders();
  registerServiceWorker();
  checkReminders();
  setInterval(checkReminders, 15000);
  setInterval(render, 60000);
  setTimeout(() => {
    if (isNativeApp() && configuredUpdateRepo()) checkForUpdates(true);
  }, 1800);
}

init();
