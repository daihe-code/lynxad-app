# 拾个向 · 盯盘优化详情 V1.3 验收记录

依据 2026-12-15 完整实现方案与确认稿，兼容 2026-11-26 V1.1。记录日期：2026-12-19。未发布、未对真实计划发起写操作。

- 二轮范围：上次 40 项未完整验收项中，25 项本地通过，15 项部分验证。U01–U32 累计 29 项本地通过、3 项部分验证；AC01–AC56 累计 44 项本地通过、12 项部分验证。
- “本地通过”指所列的隔离数据库、模拟平台或组件场景达到预期，不等于千川业务验收。部分验证项在表内逐项列明缺口；未达到上线门槛。没有连接真实广告账户或提交任何真实广告操作。
- 三轮范围：逐项复核剩余 15 项。下表“部分验证”行已更新本轮证据。历史事实、模拟补点和分层权限测试不互相替代，完整历史链新增通过 0 项；累计仍为 73 项本地通过、15 项部分验证。

## 本轮脱敏回放

- 仅解析本地存档，未导入或执行原始 SQL，未使用原登录态。计划、租户、账户、商品和素材均用测试标识；保留枚举、次序与相对间隔，金额、补造的后续变化与权限用例是对照值。不同来源不按名称强行拼接。排除清理前演示数据。
- 可用样本：10/15 迁移前备份中同一计划 4 条人工日志、昨日有数而今日无行的报表形态，另有 3 条任务提交回执；10/28 素材类型与审核字段缺失情况；11/13 终止计划与旧监测冲突；11/26 相隔 637 秒的两次暂停快照。均不代表真实站外操作来源或完整业务闭环。
- 复现与修正：旧日报响应能回滚当前两日报表，按统计日和采集时间限制覆盖；旧投放中响应能覆盖更新暂停结果，在持有租约和行锁时对比最新检查，只有同版本待处理请求可以提交，重复回执不改已送达状态。通知按业务类型分流，未携带任何操作凭证，仍由目标页和接口校权。
- 补样格式：JSON/CSV 均可，使用一致的脱敏租户、账户、计划及事件/请求/任务 ID，保留投放类型、时区、业务日、采集/生效/到达时间、状态前后值和来源。区分缺字段、空和 0，金额可同比例缩放。只提供相关行，勿提供密码、Cookie、令牌、手机号、素材原件或全库。

## 执行与范围

- web：`npm test` 474 项通过，`npm run build` 通过（Vite 大包提示）。重点为 planOptimizationStatus、optimizationRules、monitoringPresentation、inboxPresentation、optimizationInbox 及已有 optimization 系列。
- lynx-ad-app：`mvn.cmd -o "-Dtest=Optimization*,Monitoring*,WorkspaceRequestGuard*,WorkspaceSecurity*,AccountBinding*,PlanInsights*,WorkspaceAccess*,PlanStatistics*,PlanRemoteStoreIT,AuthorizationCapabilityServiceTest,BillingTrialReopenTest" test`，303 项通过，0 失败、错误或跳过。另以默认内存库运行 OptimizationDecisionPersistenceTest、OptimizationRulesTest、OptimizationDiagnosticsTest，79 项通过（重叠用例不累加）。
- 运行方式：隔离 MySQL 8.4.4 与 Redis 5.0.14.1，仅监听本机。数据库持久化 51 项使用独立临时 schema；PlanInsightsStoreIT 和 PlanRemoteStoreIT 各 6 项使用各自的验证库；MonitoringTicketsTest 使用两套 Lettuce 连接。其余用例仍有 H2、Mockito、模拟返回，不是两套完整应用或千川实测。
- 复跑必须使用可销毁的本地实例，不得填入生产连接。持久化测试以 LYNXAD_MONITOR_LOCAL_MYSQL=true 打开，127.0.0.1:55406，LYNXAD_MONITOR_TEST_PASSWORD 供临时实例使用，LYNXAD_MONITOR_REDIS_PORT=56379。报表测试单独指定 LYNXAD_INSIGHTS_TEST_URL、LYNXAD_INSIGHTS_TEST_PASSWORD。PlanRemoteStoreIT 另指定 LYNXAD_TRANSFER_TEST_URL、LYNXAD_TRANSFER_TEST_PASSWORD。未设置则持久化测试默认 H2，外部依赖用例按条件跳过。
- 浏览器：首轮检查三种分辨率、页签、记录筛选、底栏和返回；二轮用本机 Vite 挂载 Vue 实际详情、编辑和投放数据组件，模拟接口延迟、另一操作者与失权，实点新标签。无真实身份、真实平台响应；临时入口不交付。新增放弃操作验证了服务与存储层、前端状态和构建，未做带登录态的跨端实点。
- 写入契约已更新，前后端需配套发布，服务端需 Redis。按上海统计日区分发现、核实时间；工作记录保留独立过滤。旧数据缺修订、检查依据或人工来源时不猜测，分钟缺失不判断跑飞。

## V1.3 逐项验收

|编号|场景|通过标准|本次结论|证据或待验证内容|
|---|---|---|---|---|
|U01|三页签切换|各正文末尾完整当前规则默认展开，无共享规则条，规则/状态一致|本地通过|浏览器切换三页签；PlanOptimizationDetails 共用正文末尾一份 PlanMonitoringRuleSummary，无独立规则视图。|
|U02|当前规则与滚动|不点击即可查看，随正文滚动，固定底栏不遮挡最后字段|本地通过|1280×740 正文滚到底，最后一行未被底栏挡住；1440×920、1920×1080 检查内容区和底栏分离。|
|U03|规则修订标签|显示真实修订号与状态，各页一致，不硬编码V2，不暴露内部记录ID|本地通过|OptimizationDecisionPersistenceTest 核对保存、待生效、激活；revisions 取实际变更事件，无修订记录不编版本。|
|U04|广告人工暂停|规则等待投放，用户无需处理可为0，不自动恢复广告|本地通过|monitoringPresentation + 手动暂停样例，当前处理为 0；manuallyPausedPlanResumesRulesWithoutAnyDeliveryWriteEvenAboveProtectionLimit。|
|U05|用户暂停盯盘、广告在投|明示经营规则不生效、广告状态不变，不能等待投放混称|本地通过|monitoringPresentation 区分暂停规则和暂停广告；localPauseDoesNotNeedProviderAndKeepsIndependentSubscriptionAndRevisionBlocks。|
|U06|规则待核对|计入用户待办，不用查看/已读消除；未核对无经营执行|本地通过|monitoringTodos 去重，transferReviewCanReadSpendButCannotEvaluateOrWrite；只读读数不解除待核对。|
|U07|原用户暂停后核对|只保存，不自动恢复|本地通过|转投矩阵：源或目标原已暂停时，确认后仍暂停，未发平台写入。|
|U08|active与pending并存|默认显示当前有效值，待生效差异清晰，不混算|本地通过|ruleDifferences 与 serviceExpiryStagesRulesAndRecoveryRequiresTheNewVersion；已生效和待生效字段独立显示。|
|U09|ROI数据缺失、消耗可靠|ROI受限，当天保护独立；增长不放行|本地通过|dailyProtectionDoesNotWaitForRevenueAndAutoPauseIsExplicit；unverifiedLedgerAndBottleneckPreventPaidGrowth。|
|U10|分钟数据缺失|明示跑飞不可用，不用小时数据冒充|本地通过|runawayNeedsActualContinuousMinuteSamplesNotRepeatedReadsOrHourlyInterpolation；浏览器复核跨页签提醒。|
|U11|无任务与检查失败|不同文案，不合并成“暂无”或标绿|本地通过|monitoringPresentation 和 OptimizationRuleDetailsTest 分开检查状态、空列表与读取失败。|
|U12|读取时间与数据时间不同|分别存取/展示，不能读取成功即数据成熟|本地通过|报表读取和业务数据时间分离用例；recentReadCannotMakeOldEvidenceFresh。|
|U13|0、未知、无可比数据|分别展示0/不可用/原因，不补0或ROI提升|本地通过|zeroKnownNetIsDifferentFromMissingNet、missingRowsNegativeCorrectionsAndZeroSpendNeverShowImprovement、成效统计故障回放。|
|U14|完整失权或服务停止|不称基础检查正常，不自动暂停广告|本地通过|详情受限判断和 expiredAuthorizationLeavesRulesPausedEvenAfterSuccessfulPreview；未执行真实服务停用。|
|U15|积分不足且订阅有效|不一刀切停止盯盘|本地通过|indebtedAccountSkipsAutomaticGenerationBeforeDispatchAndLeavesPolicyActive；权益与生成积分分开。|
|U16|多原因并存|修复一项只解除一项，主状态和全部限制一致|本地通过|localPauseDoesNotNeedProviderAndKeepsIndependentSubscriptionAndRevisionBlocks；limitations 保留并发限制。|
|U17|普通巡检/通知/改规则|不计发现优化点及完成动作，不伪造工作量|本地通过|patrolMergesRepeatedChecksWithoutInflatingProgressAndKeepsScope；统计隔离巡检、规则变更及外部记录。|
|U18|动作提交未核实|不计完成，未知先核实不重复发送|本地通过|恢复链路模拟提交超时，重复读取投放中为 0 项完成；迟到的明确停投回读才变 1 项，只提交一次。|
|U19|外部人工暂停|有来源记录，不计小灵完成处理|部分验证|10/15 外部导入计划 4 条人工操作按相对时间跨日重放，倒序和来源正确，自动完成/保护均 0，其他租户查不到。导入计划不等于操作发生在站外；缺千川侧操作者来源及状态回读。|
|U20|主暂停、独立任务仍运行|标剩余风险/部分处理，不称风险全解除|本地通过|浏览器：主计划暂停，2 个独立任务仍在运行，显示部分生效、可能继续消耗，不自动恢复。|
|U21|改P已到线/切自动模式|预检并说明停投影响，确认仅覆盖展示范围|本地通过|到线分支重新确认：切换自动模式达到 520 时未确认返回 1815，错误分支 1804；核对本身不提交。|
|U22|保存期间广告状态变化|实质变化重新确认；普通刷新不持续打断|本地通过|resumeRechecksSpendAndRequiresConfirmationForTheNewOutcome、confirmationHashFencesChangedPlatformFacts；不以读取时刻本身作动作依据。|
|U23|两人并发/重复点击|幂等与冲突处理，不覆盖、不多发、不多计数|本地通过|Redis 双客户端争用、错误用户、强制到期；MySQL 两个事务同时批准新增额度及提交规则，分别仅一个胜出。|
|U24|切计划后旧响应到达|不污染新计划、规则卡或按钮|本地通过|浏览器：先请求慢计划 A，随后切 B，A 晚到仍保持 B，标题、规则及链接均为 B。|
|U25|当前规则卡异步刷新|使用同一计划快照，不用旧规则冒充当前，不覆盖脏表单|本地通过|浏览器：模拟另一人将保护金额改至 240，提交 175 收到 1804，编辑值保留，显示 240→175 差异；取消返回最新版本。|
|U26|只读/跨租户访问|UI受限且接口拒绝越权，数据跳转独立校验|部分验证|二轮浏览器只读禁写、403 清屏；本轮 WorkspaceSecurityTest 在两种 H2 模式重放旧身份，降级后 3 个历史 GET 可读、5 种操作拒绝，移除后 3 个入口都拒绝。另有跨租户日志隔离。缺隔离工作区多身份登录与新标签 HTTP 串测。|
|U27|计划终态与草稿|历史只读/不可首次开启，任务结束不误作主计划结束|本地通过|OptimizationRuleDetailsTest 终态管理权限关闭且转投不等同结束；草稿无已发布计划，动作入口另校验。|
|U28|1440/1920/1280|规则卡/按钮/正文无重叠，内部滚动正常，规则可读|本地通过|浏览器分别检查 1280×740、1440×920、1920×1080；非全状态全分辨率笛卡尔测试。|
|U29|日切、充值与恢复|不重置同日消耗、不自动恢复广告或用户暂停|部分验证|人工启停时间线跨日、昨日有消耗而今日无行分别回放；手动暂停不发启动。两组历史不能拼成充值因果链。缺同账户充值前后余额、当日累计消耗与恢复来源。|
|U30|工作记录无数据|正确空态，无示例事件自动插入生产|本地通过|浏览器检查工作记录空态与筛选返回；生产组件不包含演示记录。|
|U31|统计范围切换|指标/事件下钻/截至口径同步，工作记录独立筛选不串改|本地通过|protectionConfirmedTodayIsCountedByVerificationNotDiscovery；核实动作下钻取核实时间，记录筛选独立，返回保留。|
|U32|当前规则只读查看|查看、切页、滚动不产生配置变更、授权、待办完成或平台写请求|本地通过|ruleDetailsDoNotFetchPlatformIdsOrCallExternalServices；切页和滚动不调用保存/暂停/确认接口。|

## V1.1 兼容回归

|编号|场景|通过标准|本次结论|证据或待验证内容|
|---|---|---|---|---|
|AC01|草稿、发布失败无平台计划|无可用开启入口，直调同样拦截|本地通过|真实网关入口搭配测试仓库：DRAFT、REJECTED 无平台 ID 均返回 1405，未访问外部服务。|
|AC02|已完成/终止/删除|历史只读，无修改或恢复；任务结束不误作主计划终态|本地通过|终态只读与转投例外见 OptimizationRuleDetailsTest；deletedPlanStopsSamplingAndCancelsItsPendingDelivery。|
|AC03|正常运行三页签切换|状态、规则版本、成效范围一致，不触发写入|本地通过|见 U01、U32；仅一个详情快照。|
|AC04|用户暂停且广告仍投放|明示仍可能消耗，经营规则不生效，基础检查按可用性继续|本地通过|monitoringPresentation、localPauseDoesNotNeedProviderAndKeepsIndependentSubscriptionAndRevisionBlocks。|
|AC05|暂停后保存规则|仍用户暂停，不顺带恢复|本地通过|pausedEditsAndLaterVerificationDoNotChangeTheSnapshot。|
|AC06|原开启后切换投放方式|系统暂停经营规则，建立待核对事项，旧授权不可执行|本地通过|confirmedModeTransferFreezesOldAuthorizationAndNeedsFreshReviewWithoutResuming。|
|AC07|原主动暂停后切换投放方式|核对后仍暂停，按钮为确认并保存|本地通过|同 U07，确认后核对 enabled 和执行调用次数。|
|AC08|新计划ID继承配置|仅预填，新授权独立，消耗与成效不混入|本地通过|旧/新平台 ID 分别为 123/456，旧回执在读报表前被拒；新计划仅基础巡检、成效 0，重复转投回执不重复生效。|
|AC09|广告人工暂停|规则可等待投放，不发自动恢复广告请求|本地通过|手动暂停计划恢复规则不写平台测试，见 U04。|
|AC10|可靠消耗到线且有有效授权|执行前复核并按范围暂停主计划，回读后才算生效|本地通过|模拟 480 到线、确认时 520，保留最新消耗证据；仅明确 DISABLE 回读后计入。|
|AC11|恢复时已到线|自动模式明确确认本次停投，提醒模式明确只提醒|本地通过|resumeRechecksSpendAndRequiresConfirmationForTheNewOutcome、resumingReminderRulesRecordsAdviceWithoutSubmittingAPause。|
|AC12|恢复成功而停投失败/未知|两项结果分别展示，风险继续跟进，不假称全部完成|本地通过|恢复与停投结果分别断言：成功、超时待核实、明确拒绝 SKIPPED；未核实时完成数为 0。|
|AC13|主计划停投、独立任务仍运行|显示剩余风险，不擅自终止任务，不称风险完全解除|本地通过|同 U20，独立调控任务不随主计划暂停；未发独立任务操作。|
|AC14|完整失权|受限读写停止，基础检查不标正常，本地暂停可用|本地通过|失权不执行，localPauseDoesNotNeedProviderAndKeepsIndependentSubscriptionAndRevisionBlocks。|
|AC15|仅平台写权限失效|可读提醒与自动执行分开，权限恢复不静默开启自动授权|本地通过|模拟写接口单独返回 403，保留原配置，仍能领取检查、产生提醒，不自动派发。没有把网络超时或回读失败当成写拒绝。|
|AC16|灵投成员仅查看或被移除|不可改变规则，访问即时复核，不停其他用户服务|本地通过|WorkspaceSecurityTest、MonitoringTicketsTest、只读待办测试。|
|AC17|成交延迟但当日消耗可信|消耗保护继续，效果等待，增长不因未知值放行|本地通过|见 U09。|
|AC18|分钟数据缺失但当日可信|不伪造分钟判断，当日金额保护继续|本地通过|见 U10。|
|AC19|消耗和计划状态不可靠|必要恢复预检不通过，不按未知值停投或新增投入|本地通过|enablingWithoutReliableSpendDoesNotSaveRules、missingStaleOrPausedEvidenceNeverTriggersAnAction。|
|AC20|店铺/抖音号明确不能投|数据可读则追踪，显示受阻，不一刀切关闭全部监控|部分验证|已有 AWEME_ACCOUNT_DISABLED 隔离回放：不可投且不获执行权。未找到店铺级禁投状态；缺对象类型、范围、原因码、能否读报表及解除时间。不得把创建限制当成存量计划禁投。|
|AC21|单SKU或单素材异常|仅影响实际关联范围，不误停整账户|部分验证|按 10/28 历史结构回放 2 视频、2 图片、2 图文，缺审核状态不判通过或拒绝。补造一拒一过及未绑定拒审，只标记绑定的拒审素材。历史审核记录缺关联，仍需计划→商品→SKU/素材及异常/恢复记录。|
|AC22|积分0且订阅权益有效|盯盘继续，仅新的扣积分任务受限|本地通过|见 U15。|
|AC23|千川广告余额不足|资金风险可见，不自动充值或全账户停投|本地通过|回放 OFFLINE_BALANCE 和 OFFLINE_SHARED_WALLET_BALANCE，均只显示数据提示，不自动充值或停投。|
|AC24|订阅到期/服务停用|新同步与执行停止，广告不自动停，交接及历史窗口正确|部分验证|无付费服务仍可查看历史详情和投放数据，新增操作受限，恢复需新版本。11/13 样本是计划结束，不是停服。缺订阅到期、停用、交接完成、历史可见截止和续订时间。|
|AC25|重新授权、续订、用户暂停并存|修复一个仅解除一个，不能自动全恢复|本地通过|serviceExpiryStagesRulesAndRecoveryRequiresTheNewVersion、独立阻断测试。|
|AC26|多原因组合及旧通知点击|全部原因重新校验，旧动作失效，不能越权|部分验证|旧建议、接管、账户受限通知转当前处理；服务到期保留订阅入口。模拟旧角色重新校权，旧动作不可直接提交。缺同一计划多重限制并存、逐项解除及旧通知在测试登录态下的完整链。|
|AC27|普通巡检与修改规则|不计优化成果；受限时长不计完整有效时长|本地通过|巡检合并、受限观察和中断时长测试，见 U17。|
|AC28|历史保护与当前规则值不同|历史保留原版本及金额，不被新值覆盖|本地通过|事件快照保留历史规则；旧记录无依据不反推当时金额或配置。|
|AC29|系统自身平台操作回流|不误判新人工干预，不形成反复暂停|部分验证|隔离库对同一系统暂停回执重复核实：只计 1 次保护和 1 条执行结果通知，不写人工操作。缺原请求 ID、平台操作 ID、来源、回流状态及时间的关联记录。|
|AC30|暂停、恢复、跨日、充值|同日不重置消耗与已用额度；新日独立统计，旧账与跨日任务风险保留，不自动恢复广告|部分验证|人工日志保持跨日顺序；隔离账本昨日 150、今日 80 独立，暂停不释放已发额度，不自动启动。缺同一任务跨日未结、充值与暂停恢复的连续流水。|
|AC31|动作超时、双击、重复回调|幂等、先核实，不重复有费请求和成果计数|本地通过|原请求超时只回读；重复确认及重复转投完成幂等，双客户端凭证仅成功一次。不代表外部回调网关验证。|
|AC32|暂停/撤销与发送竞争|发送前拦截未发动作，已发事实如实核实|本地通过|revocationFencesNewDispatchAndKeepsSentOperations、manualTakeoverCancelsReadyButPreservesDispatchedReceipts。|
|AC33|效果不可比或无数据|明确原因，不补0、不估造挽损，不制造ROI改善|本地通过|OptimizationEffectComparisonTest 覆盖不可比、缺失、负修订、零消耗。|
|AC34|数据跳转与事件定位|计划、日期、口径一致，新页再次校验权限|部分验证|二轮两处链接实点保留计划、账户、日期和来源抽屉。本轮执行结果/恢复通知转工作记录，按发送时间取 7/30/180 天；新页三入口校权。旧通知只含计划 ID，缺原始事件关联及跨身份浏览器实测，未猜测记录行。|
|AC35|规则默认展示及窄屏|无展开前置操作，正文可滚动，固定按钮不遮挡内容|本地通过|见 U02、U28。|
|AC36|保存待生效及更严格意图|新值不假报生效，更宽旧授权不能继续越过新限制|本地通过|serviceExpiryStagesRulesAndRecoveryRequiresTheNewVersion；更严格意图使用 deferRules 阻断。|
|AC37|新统计日到来，昨日已达P|新日独立读取，不沿用昨日触发；旧记录保留且广告不自动恢复|本地通过|回放昨日 500 元修订不触发当日保护，今日 5 元仅一个新样本；上海统计日确认校验和暂停不自启通过。|
|AC38|跨日未完追投或起量任务|剩余风险保留，今日追加正增量不重复记昨日确认金额|部分验证|10/15 三条 SUCCEEDED 提交回执缺 task_status，按该形态验证未结风险不标已核实；跨日两笔仍执行中。缺追投/起量任务 ID、昨日核准额、今日实际花费、剩余预算、终态。|
|AC39|确认后跨日尚未发送|原动作作废，按新日额度与风险重新确认|本地通过|staleNextDayOrChangedVersionRequiresFreshConfirmation。|
|AC40|同日暂停、改规则、充值|不重置当天实际消耗、已用追加额度及未结风险|部分验证|同日暂停、改规则保留已发额度和未结风险；修订重放不回滚最新报表。缺同一统计日改规则、充值与实际累计消耗对应的连续记录。|
|AC41|预检后消耗正常增加但分支不变|最新预检仍合法则可提交，不因刷新版本持续退回|本地通过|480→520 同为到线分支可确认并保存 520；320→480 跨分支拒绝旧确认，未发写入。|
|AC42|确认恢复前由未到P变为到P|不静默增加停投，明确新动作后重新确认|本地通过|resumeRechecksSpendAndRequiresConfirmationForTheNewOutcome。|
|AC43|待生效版本遇异常解除|不自动激活；展示差异，本次确认通过后激活|本地通过|serviceExpiryStagesRulesAndRecoveryRequiresTheNewVersion、暂存与生效修订测试。|
|AC44|原用户暂停后确认待生效版本|新配置可确认保存，仍暂停，不自动执行|本地通过|服务、授权和规则复核三种限制与用户暂停叠加；编辑保存新值仍暂停，独立限制未被清除。|
|AC45|待生效版本放弃且已撤销授权|不复活被撤销授权，不解除独立阻断|本地通过|撤销自动授权后放弃待生效修改：原限制保留、未发动作不能派发、在途继续核实、仅一条日志。拒绝越权、过期及重复确认。|
|AC46|写权限恢复但尚未复核自动保护|观察可继续，自动执行仍阻断；确认后才恢复其授权有效性|本地通过|写拒绝后模拟读取成功仍仅提醒，预检不解除阻断，旧票不能恢复执行；恢复必须重新核对。|
|AC47|写权限确认时叠加服务到期或用户暂停|不整体恢复，列全部阻断及可执行下一步|本地通过|写拒绝后获得预检，再由用户暂停，旧确认失效；服务停止和只读优先展示。服务到期后仍保留暂停与核对门槛。|
|AC48|已核实保护暂停后外部恢复|新可靠交付阶段重新评估；有效授权履行保护，无授权仅提醒|部分验证|用两次暂停间隔加模拟已核实保护、恢复与再次到线。重复核实仅计一次，恢复后连续两次到线只出一条新事件，AUTO_PAUSE 为 READY，CONFIRM 为 RECOMMENDED。缺实际保护回执→站外恢复→再次到线及有效授权快照。|
|AC49|上次暂停结果未知且重复投放快照到达|先核实原动作，不假造新交付阶段，不重复发停投请求|本地通过|模拟停投超时后回读仍在投放，不计完成，不重发；回读明确停投后计一次。|
|AC50|迟到的旧投放状态或旧日消耗修订|不误认新恢复，不产生当前分钟跑飞；归原时间并留修订|部分验证|两次暂停间插入迟到投放状态、重复提交；旧记录取消，不产生恢复或新建议。昨日有数今日无行，补造修订、乱序和错实例，今日/昨日窗口不回滚，昨日修订不进入分钟窗。缺平台原始采集/到达时间与修订序列核对留痕。|
|AC51|ROI依赖受限但消耗保护正常|主状态及覆盖说明一致，子能力紧邻指标可见，不称全部停工|本地通过|见 U09；能力受限与全局停止分开。|
|AC52|样本不足但正常收集观察|不伪造经营结论，不仅因订单少扣除依赖可用的观察时长|本地通过|完整低样本只计观察，不允许增长决策；撤去账本证据则不计时。|
|AC53|确认凭证跨用户、跨计划或改金额复用|服务端拒绝；不生成额度占用或平台动作|本地通过|MonitoringTicketsTest 核对操作者、计划、操作、金额、过期与一次性消费；Redis 为测试替身。|
|AC54|两名管理人员并发确认新规则或有费动作|版本与额度原子校验，不覆盖、不超额、不重复动作|本地通过|两套独立 JDBC 事务与 Redis 客户端并发；规则仅一方胜出，另一方 1804；限额 200、两笔各 150 仅一笔进入 READY。未启动两套完整应用。|
|AC55|缺冻结PARAM或仅有小时桶|相应能力不假报正常、不用示例上线，分钟跑飞按受限处理|本地通过|candidateStrategyCannotCreateMerchantRoiAdviceOrEffectiveBusinessTime、分钟短窗测试。|
|AC56|旧关闭及旧授权迁移|映射用户暂停；不明意图待核对，旧授权不得静默复活|部分验证|11/13 计划已结束、规则开、PLAN_ENDED，但旧采集显示投放中。重放后保持终止，不入队、不触达平台。旧规则默认不获新增权限；缺主动关闭、系统停用及意图不明的旧配置、授权和操作日志，未迁移真实数据。|

## 联调及上线门槛

1. 已覆盖独立事务争用、Redis 一次性票据和过期、操作人/版本冲突；发布前仍应在隔离部署中检查双应用实例及完整 HTTP 认证链。新增放弃接口使用 POST /rules/discard/intent 和 POST /rules/discard，绑定操作者、计划、版本和操作名；原权限判断不变。放弃操作不解除暂停或恢复授权。
2. U26、AC26、AC34：用具备脱敏计划和旧通知的非生产工作区，分别以只读、移除、到期、转投和跨租户身份验证新标签、事件定位和拒绝结果。
3. U19、AC20、AC21、AC29、AC48、AC50：补充可脱敏回放的来源日志、店铺、抖音号、SKU/素材范围、保护动作 ID、回执与恢复阶段、采集时间及修订序列。分别核实商品全域与直播全域，不互相外推权限。
4. U29、AC24、AC30、AC38、AC40、AC56：补充充值前后消耗、跨日任务与承诺分录、服务停用/交接窗口及旧授权依据；不得凭现有开关重建用户意图。
5. 以上只需脱敏记录或隔离环境，不需要真实投放。不将平台未回读、模拟数据或访问量作为投放效果证明。
