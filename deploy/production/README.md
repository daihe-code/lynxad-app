# 应用发布来源

应用前端 `web/` 和后端 `lynx-ad-app/` 统一使用 [GitHub 应用仓库](https://github.com/daihe-code/lynxad-app)，发布分支为 `main`。Gitee 已停用，不作为拉取、推送或发布来源。

本机 `origin` 的拉取与推送地址均为 `https://github.com/daihe-code/lynxad-app.git`。

发布前先完成必要验证并推送代码，再执行 `git fetch origin main`，确认工作区干净且待发布提交与 GitHub 的 `origin/main` 一致。前后端构建使用该提交的 Git 归档，并在发布记录中保留提交哈希。

只有用户单独明确要求上线时才执行生产部署；推送代码不会自动发布。

## 团队加入专用短信

V66 停用尚未使用的旧邀请。App API 的 `SMS_TEAM_JOIN_TEMPLATE_CODE` 须使用独立于登录短信的已审核模板；共用同一个阿里云短信服务及签名，仅传 `code` 一个 6 位数字变量，团队和角色由应用核验。短信正文须说明这是团队加入专用码，仅在知情同意加入时使用。未配置或复用登录模板时，发码会失败，不会降级成登录短信。不要在日志里输出验证码。

## 普通素材生成的积分预估与超额结算

仅对新建、含视频、走先分镜后预占的普通素材批次启用。按每条视频 15 秒和所选商品卡、图文、标题数量预估；15 秒不是视频时长限制。提交时余额不足则不排队；已通过的预估在分镜确认前不记账，但不能被另一个同类请求重复使用。按分镜核算并自动预占实际可用的部分，最终只按交付结算；超额记为负余额，充值自动抵扣。不改变旧任务、补单、爆款复刻或已确认分镜的时长边界。

先完成 V64 数据库迁移，再以 `LYNX_DELIVERY_PLANNED_GENERATION_OVERAGE_ENABLED=false` 更新全部 App API 与 Web；确认所有实例都能正确读写负余额后，再开启该开关。停用只影响新请求，已接单的任务继续结算。若已有欠分或新版预估、预占未结清，不得回退到不识别相关字段的旧 App API。

## 普通生成标题审核

先部署支持 `ordinary_generated_titles` 的引擎审核 API，再部署 App API。只标记普通生成任务返回、未混入已有文案的批量标题；仍做内容审核。低风险且没有需核实的价格、优惠、资质等声明时，不以缺少无关商品或价格资料为由转人工；上传、自编或混合文案仍走原流程。打开符合条件的旧草稿时，核对原引擎回执后只重审原批次标题，保留成片、封面和已有上传回执，不重新生成或计费。该改动不需要新迁移、不清理历史审核记录，也不需要改页面。

## 支付宝电脑网站支付

商家绑定页用于把「电脑网站支付」签约商户绑定到已创建的网页应用。联调使用沙箱应用参数和沙箱网关，生产使用已上线且开通对应产品的应用参数。

| 服务端配置 | 含义 |
| --- | --- |
| `LYNX_PAYMENT_MODE=alipay` | 使用支付宝收银台 |
| `ALIPAY_APP_ID` | 已绑定的支付宝应用 ID |
| `ALIPAY_SELLER_ID` | 与收款商户匹配的支付宝商户 PID |
| `ALIPAY_PRIVATE_KEY` | PKCS#8 应用私钥，由生产密钥配置注入 |
| `ALIPAY_PUBLIC_KEY` | 普通公钥模式使用的支付宝公钥 |
| `ALIPAY_APP_CERT_PATH`、`ALIPAY_PUBLIC_CERT_PATH`、`ALIPAY_ROOT_CERT_PATH` | 证书模式使用的三份证书路径，部署时挂载到 API 容器 |
| `ALIPAY_GATEWAY` | 生产缺省为 `https://openapi.alipay.com/gateway.do`，沙箱使用其控制台显示的网关 |
| `ALIPAY_NOTIFY_URL` | `https://lynxad.cn/lynx-ad/api/v1/billing/payments/alipay/notify` |
| `ALIPAY_RETURN_ORIGIN` | `https://lynxad.cn` |

从沙箱验证一次套餐购买和一次积分充值，核对异步通知、查单和重复通知的账本流水。切换正式环境后先用内部账号小额验证同样流程。需要取消待付订单时，坤境先核对支付宝交易；已付款的订单按结算结果处理。
