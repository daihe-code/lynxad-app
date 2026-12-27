<template>
  <div class="login-page">
    <svg class="auth-icons" xmlns="http://www.w3.org/2000/svg" aria-hidden="true">
      <symbol id="ic-eye" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round">
        <path d="M2.6 12S6.1 5.9 12 5.9 21.4 12 21.4 12 17.9 18.1 12 18.1 2.6 12 2.6 12Z"/>
        <circle cx="12" cy="12" r="3.1"/>
      </symbol>
      <symbol id="ic-eye-off" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round">
        <path d="M10.6 6.1A9 9 0 0 1 12 6c5.9 0 9.4 6 9.4 6a17.4 17.4 0 0 1-3.4 4"/>
        <path d="M6.2 7.9A17.4 17.4 0 0 0 2.6 12s3.5 6 9.4 6a9.4 9.4 0 0 0 4.4-1.1"/>
        <path d="M9.9 9.9a3 3 0 0 0 4.2 4.2"/>
        <path d="m3.6 3.6 16.8 16.8"/>
      </symbol>
      <symbol id="ic-alert" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round">
        <circle cx="12" cy="12" r="9"/>
        <path d="M12 7.8v4.7M12 16.2h.01"/>
      </symbol>
    </svg>

    <header class="login-header">
      <router-link to="/" class="login-brand" aria-label="拾个向 · 返回首页">
        <img src="/shigexiang-logo.svg" alt="" width="32" height="32">
        <span>拾个向</span>
      </router-link>
      <span class="login-tagline">{{ BRAND_TAGLINE }}</span>
    </header>

    <main class="login-main">
      <section class="login-hero" aria-label="产品能力">
        <img class="login-hero__logo" src="/shigexiang-logo.svg" alt="" width="58" height="58">
        <div class="login-hero__copy">
          <Transition name="login-hero-scroll" @before-leave="hideLeavingSlide">
            <div :key="activeSlide" class="login-hero__slide">
              <h1>{{ slide.title }}<br>{{ slide.line }}</h1>
              <p>{{ slide.description }}</p>
            </div>
          </Transition>
        </div>
        <div class="login-dots" role="group" aria-label="切换产品介绍">
          <button v-for="(item, index) in slides" :key="item.title" class="login-dot" type="button"
                  :aria-label="item.title + item.line" :aria-current="index === activeSlide ? 'true' : undefined"
                  @click="selectSlide(index)">
            <span aria-hidden="true"></span>
          </button>
        </div>
      </section>

      <section class="login-panel" aria-labelledby="auth-title">
        <header class="login-panel__head">
          <h2 id="auth-title">{{ formTitle }}</h2>
          <p>{{ formHint }}</p>
          <p v-if="resetSuccess" class="login-panel__status" role="status">密码已重置，请使用新密码登录。</p>
        </header>

        <form class="auth-form" aria-labelledby="auth-title"
              novalidate v-if="!resetting && tab === 'sms'" @submit.prevent="onSmsLogin">

          <div class="field" :data-invalid="errors.smsPhone ? 'true' : undefined" data-field="phone">
            <label class="field__label" for="code-phone">手机号</label>
            <div class="field__control">
              <span class="input-affix" aria-hidden="true">+86</span>
              <input class="input tnum" id="code-phone" v-model="phone" :readonly="loading" :aria-invalid="errors.smsPhone ? true : undefined" @input="clearFieldError('smsPhone')" @blur="validateOnBlur('smsPhone')" name="phone" type="tel" inputmode="numeric"
                     autocomplete="tel-national" maxlength="11" placeholder="请输入手机号"
                     aria-describedby="code-phone-error">
            </div>
            <p class="field__error" id="code-phone-error" role="alert">
              <svg class="h-4 w-4 shrink-0" aria-hidden="true"><use href="#ic-alert"/></svg>
              <span>{{ errors.smsPhone }}</span>
            </p>
          </div>

          <div class="field" :data-invalid="errors.code ? 'true' : undefined" data-field="sms">
            <label class="field__label" for="code-sms">验证码</label>
            <div class="field__control">
              <input class="input tnum" id="code-sms" v-model="code" :readonly="loading" :aria-invalid="errors.code ? true : undefined" @input="clearFieldError('code')" @blur="validateOnBlur('code')" name="sms" type="text" inputmode="numeric"
                     autocomplete="one-time-code" maxlength="6" placeholder="请输入验证码"
                     aria-describedby="code-sms-error">
              <button class="btn-code" type="button" @click="onSend" :disabled="cooldown > 0 || sending || loading">{{ sending ? "发送中…" : cooldown > 0 ? `${cooldown}s 后重新获取` : "获取验证码" }}</button>
            </div>
            <p class="field__error" :class="{ 'field__error--visible': sendError }" id="code-sms-error" role="alert">
              <svg class="h-4 w-4 shrink-0" aria-hidden="true"><use href="#ic-alert"/></svg>
              <span>{{ sendError || errors.code }}</span>
            </p>
          </div>

          <div class="auth-legal">
            <div class="auth-legal__row" :data-attention="legalAttention ? 'true' : undefined">
              <input class="checkbox" id="code-agree" v-model="agreed" name="agree" type="checkbox"
                     :aria-invalid="legalError ? true : undefined" :aria-describedby="legalError ? 'code-legal-error' : undefined" @change="legalError = ''">
              <span>
                <label for="code-agree">我已阅读并同意</label>
                <router-link to="/legal/terms" target="_blank" rel="noopener">《用户服务协议》</router-link>
                和
                <router-link to="/legal/privacy" target="_blank" rel="noopener">《隐私政策》</router-link>
              </span>
            </div>
            <p v-if="legalError" id="code-legal-error" class="field__error legal-error" role="alert">{{ legalError }}</p>
          </div>
          <button class="btn-brand" type="submit" :disabled="loading" :data-loading="loading">{{ loading ? "登录中…" : "登录 / 注册" }}</button>
        </form>

        <form class="auth-form" aria-labelledby="auth-title"
              novalidate v-else-if="!resetting" @submit.prevent="onPasswordLogin">

          <div class="field" :data-invalid="errors.pwdPhone ? 'true' : undefined" data-field="phone">
            <label class="field__label" for="pwd-phone">手机号</label>
            <div class="field__control">
              <span class="input-affix" aria-hidden="true">+86</span>
              <input class="input tnum" id="pwd-phone" v-model="pwdPhone" :readonly="loading" :aria-invalid="errors.pwdPhone ? true : undefined" @input="clearFieldError('pwdPhone')" @blur="validateOnBlur('pwdPhone')" name="phone" type="tel" inputmode="numeric"
                     autocomplete="tel-national" maxlength="11" placeholder="请输入手机号"
                     aria-describedby="pwd-phone-error">
            </div>
            <p class="field__error" id="pwd-phone-error" role="alert">
              <svg class="h-4 w-4 shrink-0" aria-hidden="true"><use href="#ic-alert"/></svg>
              <span>{{ errors.pwdPhone }}</span>
            </p>
          </div>

          <div class="field" :data-invalid="errors.password ? 'true' : undefined" data-field="password">
            <label class="field__label" for="pwd-password">密码</label>
            <div class="field__control">
              <input class="input" id="pwd-password" v-model="password" :readonly="loading" :aria-invalid="errors.password ? true : undefined" @input="clearFieldError('password')" @blur="validateOnBlur('password')" name="password" :type="showPassword ? 'text' : 'password'"
                     autocomplete="current-password" maxlength="20" placeholder="请输入密码"
                     aria-describedby="pwd-password-error">
              <button class="input-icon-btn" type="button" @click="showPassword = !showPassword"
                      :aria-label="showPassword ? '隐藏密码' : '显示密码'" :aria-pressed="showPassword">
                <svg width="17" height="17" aria-hidden="true"><use :href="showPassword ? '#ic-eye-off' : '#ic-eye'"/></svg>
              </button>
            </div>
            <p class="field__error" id="pwd-password-error" role="alert">
              <svg class="h-4 w-4 shrink-0" aria-hidden="true"><use href="#ic-alert"/></svg>
              <span>{{ errors.password }}</span>
            </p>
          </div>

          <button class="auth-forgot auth-forgot--right" type="button" :disabled="loading" @click="openPasswordReset">忘记密码？</button>

          <div class="auth-legal">
            <div class="auth-legal__row" :data-attention="legalAttention ? 'true' : undefined">
              <input class="checkbox" id="pwd-agree" v-model="agreed" name="agree" type="checkbox"
                     :aria-invalid="legalError ? true : undefined" :aria-describedby="legalError ? 'pwd-legal-error' : undefined" @change="legalError = ''">
              <span>
                <label for="pwd-agree">我已阅读并同意</label>
                <router-link to="/legal/terms" target="_blank" rel="noopener">《用户服务协议》</router-link>
                和
                <router-link to="/legal/privacy" target="_blank" rel="noopener">《隐私政策》</router-link>
              </span>
            </div>
            <p v-if="legalError" id="pwd-legal-error" class="field__error legal-error" role="alert">{{ legalError }}</p>
          </div>
          <button class="btn-brand" type="submit" :disabled="loading" :data-loading="loading">{{ loading ? "登录中…" : "登录" }}</button>
        </form>

        <form v-else class="auth-form" novalidate aria-label="重置密码" @submit.prevent="onResetPassword">
          <div class="field" :data-invalid="errors.smsPhone ? 'true' : undefined">
            <label class="field__label" for="reset-phone">手机号</label>
            <div class="field__control">
              <span class="input-affix" aria-hidden="true">+86</span>
              <input id="reset-phone" v-model="phone" class="input tnum" name="phone" type="tel" inputmode="numeric" autocomplete="tel-national" maxlength="11" placeholder="请输入手机号" :readonly="loading" :aria-invalid="errors.smsPhone ? true : undefined" aria-describedby="reset-phone-error" @input="clearFieldError('smsPhone')" @blur="validateOnBlur('smsPhone')">
            </div>
            <p id="reset-phone-error" class="field__error" role="alert"><span>{{ errors.smsPhone }}</span></p>
          </div>
          <div class="field" :data-invalid="errors.code ? 'true' : undefined">
            <label class="field__label" for="reset-code">验证码</label>
            <div class="field__control">
              <input id="reset-code" v-model="code" class="input tnum" name="code" type="text" inputmode="numeric" autocomplete="one-time-code" maxlength="6" placeholder="请输入验证码" :readonly="loading" :aria-invalid="errors.code ? true : undefined" aria-describedby="reset-code-error" @input="clearFieldError('code')" @blur="validateOnBlur('code')">
              <button class="btn-code" type="button" :disabled="cooldown > 0 || sending || loading" @click="onSend">{{ sending ? "发送中…" : cooldown > 0 ? `${cooldown}s 后重新获取` : "获取验证码" }}</button>
            </div>
            <p id="reset-code-error" class="field__error" :class="{ 'field__error--visible': sendError }" role="alert"><span>{{ sendError || errors.code }}</span></p>
          </div>
          <div class="field" :data-invalid="errors.newPassword ? 'true' : undefined">
            <label class="field__label" for="reset-password">新密码</label>
            <div class="field__control">
              <input id="reset-password" v-model="newPassword" class="input" name="newPassword" type="password" autocomplete="new-password" placeholder="8–20 位，包含字母和数字" :readonly="loading" :aria-invalid="errors.newPassword ? true : undefined" aria-describedby="reset-password-error" @input="clearFieldError('newPassword'); clearFieldError('confirmPassword')" @blur="validateOnBlur('newPassword')">
            </div>
            <p id="reset-password-error" class="field__error" role="alert"><span>{{ errors.newPassword }}</span></p>
          </div>
          <div class="field" :data-invalid="errors.confirmPassword ? 'true' : undefined">
            <label class="field__label" for="reset-confirm">确认新密码</label>
            <div class="field__control">
              <input id="reset-confirm" v-model="confirmPassword" class="input" name="confirmPassword" type="password" autocomplete="new-password" placeholder="请再次输入新密码" :readonly="loading" :aria-invalid="errors.confirmPassword ? true : undefined" aria-describedby="reset-confirm-error" @input="clearFieldError('confirmPassword')" @blur="validateOnBlur('confirmPassword')">
            </div>
            <p id="reset-confirm-error" class="field__error" role="alert"><span>{{ errors.confirmPassword }}</span></p>
          </div>
          <button class="btn-brand" type="submit" :disabled="loading" :data-loading="loading">{{ loading ? '重置中…' : '重置密码' }}</button>
          <button class="auth-forgot" type="button" :disabled="loading" @click="switchTab('password', true)">返回密码登录</button>
        </form>
        <div v-if="!resetting" class="login-switch">
          <button type="button" :disabled="loading" @click="switchTab(tab === 'sms' ? 'password' : 'sms', true)">
            {{ tab === 'sms' ? '使用密码登录' : '使用验证码登录 / 注册' }} <span aria-hidden="true">→</span>
          </button>
        </div>
      </section>
    </main>

    <footer class="login-footer">
      <p>© 2026 拾个向 <span aria-hidden="true">·</span> {{ BRAND_TAGLINE }}</p>
      <nav v-if="hasClosureReceipt || hasTerminationReceipt" aria-label="账号帮助">
        <router-link v-if="hasClosureReceipt" to="/account-closure-progress">查看账号注销进度</router-link>
        <router-link v-if="hasTerminationReceipt" to="/team-termination-progress">查询历史服务处理进度</router-link>
      </nav>
    </footer>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, reactive, ref } from "vue";
import { useRoute, useRouter } from "vue-router";
import { ElMessage } from "element-plus";
import { BRAND_TAGLINE } from "@/brand";
import { resetPassword, sendSms } from "@/features/tenant/authApi";
import { resetPasswordError } from "./loginRecovery";
import { LOGIN_EXPIRED_MESSAGE, requestFailure } from "@/api/apiErrors";
import { takeExpiryNotice } from "@/api/session";
import { useUserStore } from "@/stores/user";
import { isCnMobile } from "@/utils/phone";
import { savedClosure } from "@/features/tenant/accountClosureApi";
import { savedTermination } from '@/features/tenant/workspaceTerminationApi';

const route = useRoute(), router = useRouter(), user = useUserStore();
const hasClosureReceipt = Boolean(savedClosure());
const hasTerminationReceipt = Boolean(savedTermination());
type LoginTab = "sms" | "password";
type FieldKey = "smsPhone" | "code" | "pwdPhone" | "password" | "newPassword" | "confirmPassword";
const tab = ref<LoginTab>(route.query.tab === "password" ? "password" : "sms");
const phone = ref(""), code = ref(""), pwdPhone = ref(""), password = ref("");
const agreed = ref(false), showPassword = ref(false);
const resetting = ref(false), resetSuccess = ref(false), newPassword = ref(""), confirmPassword = ref("");
const loading = ref(false), sending = ref(false), cooldown = ref(0);
const sendError = ref("");
const errors = reactive<Record<FieldKey, string>>({ smsPhone: "", code: "", pwdPhone: "", password: "", newPassword: "", confirmPassword: "" });
const legalAttention = ref(false), legalError = ref("");
const fieldIds: Record<FieldKey, string> = { smsPhone: "code-phone", code: "code-sms", pwdPhone: "pwd-phone", password: "pwd-password", newPassword: "reset-password", confirmPassword: "reset-confirm" };
let timer: number | undefined, attentionTimer: number | undefined;
let previousTitle = "";
let disposed = false;

const slides = [
  { title: "官方平台接入，", line: "投放一站完成。", description: "连接已支持的媒体账户，在一处创建并提交投放计划。" },
  { title: "创意素材批量生成，", line: "省心更省力。", description: "围绕商品生成短视频、图片和图文，轻松准备投放素材。" },
  { title: "专业盯盘优化，", line: "投放更有依据。", description: "持续分析消耗与效果，及时识别风险、发现调整机会。" },
  { title: "投放持续有人盯，", line: "关键决策你做主。", description: `${BRAND_TAGLINE}持续跟进，调整按你的确认与授权范围执行。` },
] as const;
const carouselIntervalMs = 3000;
const activeSlide = ref(0);
const slide = computed(() => slides[activeSlide.value]!);
const formTitle = computed(() => resetting.value ? "找回密码" : tab.value === "sms" ? "登录 / 注册" : "密码登录");
const formHint = computed(() => resetting.value ? "验证手机号后设置新密码" : tab.value === "sms" ? "手机号验证通过后，未注册用户将自动注册" : "使用已注册的手机号登录");
let carouselTimer: number | undefined;
let reducedMotion: MediaQueryList | undefined;

function hideLeavingSlide(el: Element) {
  el.setAttribute("aria-hidden", "true");
}

function clearCarouselTimer() {
  if (carouselTimer !== undefined) window.clearInterval(carouselTimer);
  carouselTimer = undefined;
}
function syncCarousel() {
  clearCarouselTimer();
  if (!document.hidden && !reducedMotion?.matches) {
    carouselTimer = window.setInterval(() => {
      if (!document.hidden) activeSlide.value = (activeSlide.value + 1) % slides.length;
    }, carouselIntervalMs);
  }
}
function selectSlide(index: number) {
  activeSlide.value = index;
  // Give the selected slide a full interval, even just before an automatic switch.
  syncCarousel();
}

onMounted(() => {
  if (takeExpiryNotice()) ElMessage.error(LOGIN_EXPIRED_MESSAGE);
  previousTitle = document.title;
  document.title = "拾个向";
  reducedMotion = window.matchMedia("(prefers-reduced-motion: reduce)");
  reducedMotion.addEventListener("change", syncCarousel);
  document.addEventListener("visibilitychange", syncCarousel);
  window.addEventListener("pagehide", clearCarouselTimer);
  window.addEventListener("pageshow", syncCarousel);
  syncCarousel();
});
onUnmounted(() => {
  disposed = true;
  document.title = previousTitle;
  clearCarouselTimer();
  document.removeEventListener("visibilitychange", syncCarousel);
  window.removeEventListener("pagehide", clearCarouselTimer);
  window.removeEventListener("pageshow", syncCarousel);
  reducedMotion?.removeEventListener("change", syncCarousel);
  if (timer) window.clearInterval(timer);
  if (attentionTimer) window.clearTimeout(attentionTimer);
});

function valueOf(key: FieldKey) {
  return { smsPhone: phone.value.trim(), code: code.value.trim(), pwdPhone: pwdPhone.value.trim(), password: password.value, newPassword: newPassword.value, confirmPassword: confirmPassword.value }[key];
}
function validateField(key: FieldKey) {
  const value = valueOf(key);
  if (key === "newPassword") {
    errors[key] = resetPasswordError(value);
    return !errors[key];
  }
  if (key === "confirmPassword") {
    errors[key] = value && value === newPassword.value ? "" : "两次输入的密码不一致";
    return !errors[key];
  }
  const valid = key === "code" ? /^\d{6}$/.test(value) : key === "password" ? value.length >= 6 && value.length <= 20 : isCnMobile(value);
  errors[key] = valid ? "" : key === "code" ? "请输入 6 位数字验证码" : key === "password" ? "密码长度需为 6–20 位" : "请输入 11 位有效手机号";
  return valid;
}
function clearFieldError(key: FieldKey) {
  if (key === "smsPhone" || key === "code") sendError.value = "";
  if (errors[key]) validateField(key);
}
function validateOnBlur(key: FieldKey) { if (valueOf(key)) validateField(key); }

async function switchTab(next: LoginTab, focus = false) {
  if (loading.value) return;
  if (next !== tab.value || resetting.value) {
    const retainedPhone = resetting.value || tab.value === "sms" ? phone.value : pwdPhone.value;
    phone.value = retainedPhone;
    pwdPhone.value = retainedPhone;
    clearSensitiveFields();
  }
  resetting.value = false;
  resetSuccess.value = false;
  tab.value = next;
  legalError.value = "";
  if (focus) { await nextTick(); document.getElementById(next === "sms" ? "code-phone" : "pwd-phone")?.focus(); }
}
function clearSensitiveFields() {
  sendError.value = "";
  password.value = "";
  code.value = "";
  newPassword.value = "";
  confirmPassword.value = "";
  showPassword.value = false;
  for (const key of Object.keys(errors) as FieldKey[]) errors[key] = "";
  legalError.value = "";
  legalAttention.value = false;
}
async function openPasswordReset() {
  if (loading.value) return;
  phone.value = pwdPhone.value;
  clearSensitiveFields();
  resetSuccess.value = false;
  resetting.value = true;
  await nextTick();
  document.getElementById("reset-phone")?.focus();
}
function focusField(key: FieldKey) {
  const id = resetting.value && key === "smsPhone" ? "reset-phone" : resetting.value && key === "code" ? "reset-code" : fieldIds[key];
  document.getElementById(id)?.focus();
}

function startCooldown(seconds: number) {
  if (timer) window.clearInterval(timer);
  const deadline = Date.now() + seconds * 1000;
  const update = () => {
    cooldown.value = Math.max(0, Math.ceil((deadline - Date.now()) / 1000));
    if (cooldown.value === 0 && timer) { window.clearInterval(timer); timer = undefined; }
  };
  update();
  timer = window.setInterval(update, 1000);
}
async function onSend() {
  if (sending.value || cooldown.value > 0 || loading.value) return;
  sendError.value = "";
  if (!validateField("smsPhone")) {
    errors.smsPhone = "手机号错误，验证码发送失败";
    focusField("smsPhone");
    return;
  }
  const recipient = phone.value.trim();
  sending.value = true;
  try {
    const result = await sendSms(recipient, { headers: { "X-Quiet-Request": "true" } });
    if (disposed) return;
    const seconds = result.cooldownSec ?? result.ttlSec;
    if (Number.isFinite(seconds) && seconds > 0) startCooldown(seconds);
  } catch (error) {
    if (disposed || recipient !== phone.value.trim()) return;
    const failure = requestFailure(error, { method: "POST" });
    if (failure.kind === "CANCELLED") return;
    if (failure.code === 1001) {
      errors.smsPhone = failure.message;
      focusField("smsPhone");
    } else sendError.value = failure.message;
  }
  finally { sending.value = false; }
}

function validateForm(keys: FieldKey[]) {
  keys.forEach(validateField);
  if (!agreed.value) {
    legalError.value = "请先勾选用户服务协议和隐私政策";
    legalAttention.value = true;
    if (attentionTimer) window.clearTimeout(attentionTimer);
    attentionTimer = window.setTimeout(() => { legalAttention.value = false; }, 400);
  } else legalError.value = "";
  const invalid = keys.find(key => errors[key]);
  if (invalid || !agreed.value) {
    document.getElementById(invalid ? fieldIds[invalid] : tab.value === "sms" ? "code-agree" : "pwd-agree")?.focus();
    return false;
  }
  return true;
}
async function onSmsLogin() {
  if (loading.value || !validateForm(["smsPhone", "code"])) return;
  loading.value = true;
  try {
    await user.loginBySms(phone.value.trim(), code.value.trim());
    if (!disposed) await afterLogin();
  } catch { /* The API interceptor reports failed authentication. */ }
  finally { loading.value = false; }
}
async function onPasswordLogin() {
  if (loading.value || !validateForm(["pwdPhone", "password"])) return;
  loading.value = true;
  try {
    await user.loginByPassword(pwdPhone.value.trim(), password.value);
    if (!disposed) await afterLogin();
  } catch { /* Keep the form available for correction and retry. */ }
  finally { loading.value = false; }
}
async function onResetPassword() {
  if (loading.value) return;
  const keys: FieldKey[] = ["smsPhone", "code", "newPassword", "confirmPassword"];
  keys.forEach(validateField);
  const invalid = keys.find(key => errors[key]);
  if (invalid) { focusField(invalid); return; }
  loading.value = true;
  try {
    await resetPassword(phone.value.trim(), code.value.trim(), newPassword.value);
    if (disposed) return;
    loading.value = false;
    await switchTab("password", true);
    resetSuccess.value = true;
  } catch { /* The API interceptor reports reset failures and leaves the form available. */ }
  finally { loading.value = false; }
}
async function afterLogin() {
  // Only the service plans link can override the default entry. Route guards still enforce onboarding and roles.
  const destination = route.query.redirect === "/subscription" ? "/subscription" : await user.entryPath();
  if (!disposed && user.isLoggedIn) await router.replace(destination);
}
</script>

<style scoped src="./login.css"></style>
