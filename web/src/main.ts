import { createApp } from "vue";
import { createPinia } from "pinia";
import { VueQueryPlugin } from "@tanstack/vue-query";
import ElementPlus from "element-plus";
import zhCn from "element-plus/es/locale/lang/zh-cn";
import "element-plus/dist/index.css";
import App from "./App.vue";
import router from "./router";
import { installPointerFocus } from "./utils/pointerFocus";
import "./styles/tokens.css";

const app = createApp(App);
app.use(createPinia());
app.use(router);
app.use(VueQueryPlugin);
app.use(ElementPlus, { locale: zhCn });
app.onUnmount(installPointerFocus(document));
app.mount("#app");
