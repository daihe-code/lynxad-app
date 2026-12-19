# 拾个向 · 盯盘优化详情 V1.3 验收记录

依据 2026-12-15 完整实现方案与确认稿，兼容 2026-11-26 V1.1。记录日期：2026-12-19。未发布、未对真实计划发起写操作。

- U01–U32：22 项本地通过，3 项代码核对，7 项待联调。
- AC01–AC56：26 项本地通过，7 项代码核对，23 项待联调。
- “本地通过”指自动测试、组件样例或浏览器操作验证了所列行为，不代表真实平台验证；“代码核对”未完整执行该组合场景；“待联调”不能判为通过。尚未达到上线验收门槛。

## 执行与范围

- web：`npm test` 471 通过，`npm run build` 通过（Vite 大包提示）。前端用例主要在 monitoringPresentation.test.mjs、optimizationInbox.test.mjs 及已有 optimization 系列。
- lynx-ad-app：`mvn.cmd -o "-Dtest=Optimization*,Monitoring*,WorkspaceRequestGuard*,WorkspaceSecurity*,AccountBinding*,PlanInsights*,WorkspaceAccess*,PlanStatistics*" test`，269 项，263 通过、0 失败、0 错误。PlanInsightsStoreIT 的 6 项因没有配置隔离 MySQL 测试库 LYNXAD_INSIGHTS_TEST_URL 跳过。H2 与 Mockito 不是 MySQL、Redis 及千川实测。
- 浏览器：临时入口挂载真实详情组件与测试快照。1280×740 成效底部、1440×920 当前处理、1920×1080 记录空态；检查页签、筛选与下钻返回、底栏、两处链接目标。未登录真实目标页面。示例数据及临时入口不交付。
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
|U07|原用户暂停后核对|只保存，不自动恢复|代码核对|confirmTransferred 和 PlanOptimizationRules 按原开启意图处理；原暂停与转投叠加还需业务账户回放。|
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
|U18|动作提交未核实|不计完成，未知先核实不重复发送|待联调|submittedTimeoutUsesReadbackAndNeverResends、reviewIsIdempotentAndOnlyRealReadbackCountsAsCompleted 已通过；待真实请求、回执及计数核对。|
|U19|外部人工暂停|有来源记录，不计小灵完成处理|待联调|onlyRecordedManualChangesAreExternalAndNeverCountedAsWork 已通过。仅标注有记录来源的人工操作，纯平台外部变更待核实来源。|
|U20|主暂停、独立任务仍运行|标剩余风险/部分处理，不称风险全解除|待联调|独立调控任务列表及风险提示已核对，需平台主计划和独立任务并存时的实际回读。|
|U21|改P已到线/切自动模式|预检并说明停投影响，确认仅覆盖展示范围|待联调|服务端 inspect、LIMIT_PAUSE 二次确认及执行范围测试已过；需已授权平台的到线回执。|
|U22|保存期间广告状态变化|实质变化重新确认；普通刷新不持续打断|本地通过|resumeRechecksSpendAndRequiresConfirmationForTheNewOutcome、confirmationHashFencesChangedPlatformFacts；不以读取时刻本身作动作依据。|
|U23|两人并发/重复点击|幂等与冲突处理，不覆盖、不多发、不多计数|待联调|版本、账户锁、单次凭证、重复派发本地测试已过；并发数据库与真实 Redis 跨实例待验。|
|U24|切计划后旧响应到达|不污染新计划、规则卡或按钮|代码核对|PlanOptimizationDetails.load 使用请求序号、计划/账户、已知租户与版本防旧响应；未实测乱序网络切租户。|
|U25|当前规则卡异步刷新|使用同一计划快照，不用旧规则冒充当前，不覆盖脏表单|代码核对|同一快照派生规则；编辑不套用轮询，冲突保留输入并提供最新值。双浏览器并发编辑待验。|
|U26|只读/跨租户访问|UI受限且接口拒绝越权，数据跳转独立校验|待联调|归属先校验、只读待办、工作区与绑定测试已过；已核对两处新标签 href，登录目标页的各身份访问待验。|
|U27|计划终态与草稿|历史只读/不可首次开启，任务结束不误作主计划结束|本地通过|OptimizationRuleDetailsTest 终态管理权限关闭且转投不等同结束；草稿无已发布计划，动作入口另校验。|
|U28|1440/1920/1280|规则卡/按钮/正文无重叠，内部滚动正常，规则可读|本地通过|浏览器分别检查 1280×740、1440×920、1920×1080；非全状态全分辨率笛卡尔测试。|
|U29|日切、充值与恢复|不重置同日消耗、不自动恢复广告或用户暂停|待联调|同日保护及过日确认测试已过；充值、真实跨日运行与平台同步待联调。|
|U30|工作记录无数据|正确空态，无示例事件自动插入生产|本地通过|浏览器检查工作记录空态与筛选返回；生产组件不包含演示记录。|
|U31|统计范围切换|指标/事件下钻/截至口径同步，工作记录独立筛选不串改|本地通过|protectionConfirmedTodayIsCountedByVerificationNotDiscovery；核实动作下钻取核实时间，记录筛选独立，返回保留。|
|U32|当前规则只读查看|查看、切页、滚动不产生配置变更、授权、待办完成或平台写请求|本地通过|ruleDetailsDoNotFetchPlatformIdsOrCallExternalServices；切页和滚动不调用保存/暂停/确认接口。|

## V1.1 兼容回归

|编号|场景|通过标准|本次结论|证据或待验证内容|
|---|---|---|---|---|
|AC01|草稿、发布失败无平台计划|无可用开启入口，直调同样拦截|代码核对|列表发布条件、rulesUnavailable、gateway.rulePlan 均检查平台计划身份。|
|AC02|已完成/终止/删除|历史只读，无修改或恢复；任务结束不误作主计划终态|本地通过|终态只读与转投例外见 OptimizationRuleDetailsTest；deletedPlanStopsSamplingAndCancelsItsPendingDelivery。|
|AC03|正常运行三页签切换|状态、规则版本、成效范围一致，不触发写入|本地通过|见 U01、U32；仅一个详情快照。|
|AC04|用户暂停且广告仍投放|明示仍可能消耗，经营规则不生效，基础检查按可用性继续|本地通过|monitoringPresentation、localPauseDoesNotNeedProviderAndKeepsIndependentSubscriptionAndRevisionBlocks。|
|AC05|暂停后保存规则|仍用户暂停，不顺带恢复|本地通过|pausedEditsAndLaterVerificationDoNotChangeTheSnapshot。|
|AC06|原开启后切换投放方式|系统暂停经营规则，建立待核对事项，旧授权不可执行|本地通过|confirmedModeTransferFreezesOldAuthorizationAndNeedsFreshReviewWithoutResuming。|
|AC07|原主动暂停后切换投放方式|核对后仍暂停，按钮为确认并保存|代码核对|见 U07；保留用户暂停意图。|
|AC08|新计划ID继承配置|仅预填，新授权独立，消耗与成效不混入|待联调|新旧计划键和账户隔离已核对；需真实转投产生新 ID 验证继承边界。|
|AC09|广告人工暂停|规则可等待投放，不发自动恢复广告请求|本地通过|手动暂停计划恢复规则不写平台测试，见 U04。|
|AC10|可靠消耗到线且有有效授权|执行前复核并按范围暂停主计划，回读后才算生效|待联调|dailyProtectionDoesNotWaitForRevenueAndAutoPauseIsExplicit、pauseIsOnlyVerifiedWhenThePlanWasExplicitlyDisabled；需真实平台回读。|
|AC11|恢复时已到线|自动模式明确确认本次停投，提醒模式明确只提醒|本地通过|resumeRechecksSpendAndRequiresConfirmationForTheNewOutcome、resumingReminderRulesRecordsAdviceWithoutSubmittingAPause。|
|AC12|恢复成功而停投失败/未知|两项结果分别展示，风险继续跟进，不假称全部完成|待联调|已检查恢复结果与 pauseStatus 分支，待平台超时/失败回放。|
|AC13|主计划停投、独立任务仍运行|显示剩余风险，不擅自终止任务，不称风险完全解除|待联调|见 U20，独立任务仍需实际清单。|
|AC14|完整失权|受限读写停止，基础检查不标正常，本地暂停可用|本地通过|失权不执行，localPauseDoesNotNeedProviderAndKeepsIndependentSubscriptionAndRevisionBlocks。|
|AC15|仅平台写权限失效|可读提醒与自动执行分开，权限恢复不静默开启自动授权|待联调|明确的授权异常阻断写操作；仅写失权与恢复需平台分权限联调。|
|AC16|灵投成员仅查看或被移除|不可改变规则，访问即时复核，不停其他用户服务|本地通过|WorkspaceSecurityTest、MonitoringTicketsTest、只读待办测试。|
|AC17|成交延迟但当日消耗可信|消耗保护继续，效果等待，增长不因未知值放行|本地通过|见 U09。|
|AC18|分钟数据缺失但当日可信|不伪造分钟判断，当日金额保护继续|本地通过|见 U10。|
|AC19|消耗和计划状态不可靠|必要恢复预检不通过，不按未知值停投或新增投入|本地通过|enablingWithoutReliableSpendDoesNotSaveRules、missingStaleOrPausedEvidenceNeverTriggersAnAction。|
|AC20|店铺/抖音号明确不能投|数据可读则追踪，显示受阻，不一刀切关闭全部监控|待联调|aConfirmedPlatformBlockDoesNotDependOnTheStatisticsEndpoint；待实测店铺、抖音号异常字段。|
|AC21|单SKU或单素材异常|仅影响实际关联范围，不误停整账户|待联调|关联对象问题和库存用例已过；待平台核对具体对象范围。|
|AC22|积分0且订阅权益有效|盯盘继续，仅新的扣积分任务受限|本地通过|见 U15。|
|AC23|千川广告余额不足|资金风险可见，不自动充值或全账户停投|待联调|platformBudgetBottleneckIsAnAdvisoryAndDoesNotConfuseAccountBudgetWithPlanBudget；平台余额不足需单独联调。|
|AC24|订阅到期/服务停用|新同步与执行停止，广告不自动停，交接及历史窗口正确|待联调|到期权限、服务阻断已测；历史窗口及停服交接需生命周期联调。|
|AC25|重新授权、续订、用户暂停并存|修复一个仅解除一个，不能自动全恢复|本地通过|serviceExpiryStagesRulesAndRecoveryRequiresTheNewVersion、独立阻断测试。|
|AC26|多原因组合及旧通知点击|全部原因重新校验，旧动作失效，不能越权|代码核对|入口重取快照；核对前重新验证主体、版本和当天状态。过期通知深链需登录回放。|
|AC27|普通巡检与修改规则|不计优化成果；受限时长不计完整有效时长|本地通过|巡检合并、受限观察和中断时长测试，见 U17。|
|AC28|历史保护与当前规则值不同|历史保留原版本及金额，不被新值覆盖|本地通过|事件快照保留历史规则；旧记录无依据不反推当时金额或配置。|
|AC29|系统自身平台操作回流|不误判新人工干预，不形成反复暂停|待联调|前后状态、动作 ID 及原回执核对已有本地测试；平台回流需实测。|
|AC30|暂停、恢复、跨日、充值|同日不重置消耗与已用额度；新日独立统计，旧账与跨日任务风险保留，不自动恢复广告|待联调|restartedMonitoringUsesNewWindowsButKeepsDailySpendProtection；见 U29。|
|AC31|动作超时、双击、重复回调|幂等、先核实，不重复有费请求和成果计数|待联调|journalDispatchIsAtMostOnceAndTenantScoped、submittedTimeoutOnlyRechecksAfterRestart；平台重复回调待验。|
|AC32|暂停/撤销与发送竞争|发送前拦截未发动作，已发事实如实核实|本地通过|revocationFencesNewDispatchAndKeepsSentOperations、manualTakeoverCancelsReadyButPreservesDispatchedReceipts。|
|AC33|效果不可比或无数据|明确原因，不补0、不估造挽损，不制造ROI改善|本地通过|OptimizationEffectComparisonTest 覆盖不可比、缺失、负修订、零消耗。|
|AC34|数据跳转与事件定位|计划、日期、口径一致，新页再次校验权限|待联调|计划名和投放数据链接均核对 href、target；实际身份跳转与记录定位待验。|
|AC35|规则默认展示及窄屏|无展开前置操作，正文可滚动，固定按钮不遮挡内容|本地通过|见 U02、U28。|
|AC36|保存待生效及更严格意图|新值不假报生效，更宽旧授权不能继续越过新限制|本地通过|serviceExpiryStagesRulesAndRecoveryRequiresTheNewVersion；更严格意图使用 deferRules 阻断。|
|AC37|新统计日到来，昨日已达P|新日独立读取，不沿用昨日触发；旧记录保留且广告不自动恢复|待联调|统计日分桶和新日确认校验已测；待跨日平台回放。|
|AC38|跨日未完追投或起量任务|剩余风险保留，今日追加正增量不重复记昨日确认金额|待联调|positiveCommitmentsSurviveDispatchTimeoutAndRetries；跨日未结任务和当日正增量需真实明细。|
|AC39|确认后跨日尚未发送|原动作作废，按新日额度与风险重新确认|本地通过|staleNextDayOrChangedVersionRequiresFreshConfirmation。|
|AC40|同日暂停、改规则、充值|不重置当天实际消耗、已用追加额度及未结风险|待联调|已测同日消耗和额度保留；真实充值事件未触发。|
|AC41|预检后消耗正常增加但分支不变|最新预检仍合法则可提交，不因刷新版本持续退回|代码核对|恢复绑定版本、日期、状态和分支；非实质读取时刻不纳入。普通消耗变化需连续快照联调。|
|AC42|确认恢复前由未到P变为到P|不静默增加停投，明确新动作后重新确认|本地通过|resumeRechecksSpendAndRequiresConfirmationForTheNewOutcome。|
|AC43|待生效版本遇异常解除|不自动激活；展示差异，本次确认通过后激活|本地通过|serviceExpiryStagesRulesAndRecoveryRequiresTheNewVersion、暂存与生效修订测试。|
|AC44|原用户暂停后确认待生效版本|新配置可确认保存，仍暂停，不自动执行|代码核对|用户暂停时保存走 pauseOrEditPausedRules；待生效、转投组合需回放。|
|AC45|待生效版本放弃且已撤销授权|不复活被撤销授权，不解除独立阻断|代码核对|核对授权撤销及 hold 保留；未执行放弃待生效的全流程回放。|
|AC46|写权限恢复但尚未复核自动保护|观察可继续，自动执行仍阻断；确认后才恢复其授权有效性|待联调|失权恢复后需重新核对，实际平台只写权限恢复待验。|
|AC47|写权限确认时叠加服务到期或用户暂停|不整体恢复，列全部阻断及可执行下一步|待联调|多原因并存的本地测试已过；写失权叠加到期待平台联调。|
|AC48|已核实保护暂停后外部恢复|新可靠交付阶段重新评估；有效授权履行保护，无授权仅提醒|待联调|deliveryRestartExpiresUnsentAdviceButKeepsDispatchedAllowance；需人工恢复后的真实再投阶段。|
|AC49|上次暂停结果未知且重复投放快照到达|先核实原动作，不假造新交付阶段，不重复发停投请求|待联调|submittedTimeoutUsesReadbackAndNeverResends；需原暂停回执核对。|
|AC50|迟到的旧投放状态或旧日消耗修订|不误认新恢复，不产生当前分钟跑飞；归原时间并留修订|待联调|有序观察、负修订和分钟短窗测试已过；平台迟到修订需真实源数据。|
|AC51|ROI依赖受限但消耗保护正常|主状态及覆盖说明一致，子能力紧邻指标可见，不称全部停工|本地通过|见 U09；能力受限与全局停止分开。|
|AC52|样本不足但正常收集观察|不伪造经营结论，不仅因订单少扣除依赖可用的观察时长|代码核对|观察样本和依赖完整性分别判断；仍需足时低样本窗口回放。|
|AC53|确认凭证跨用户、跨计划或改金额复用|服务端拒绝；不生成额度占用或平台动作|本地通过|MonitoringTicketsTest 核对操作者、计划、操作、金额、过期与一次性消费；Redis 为测试替身。|
|AC54|两名管理人员并发确认新规则或有费动作|版本与额度原子校验，不覆盖、不超额、不重复动作|待联调|dailyCapAndWrongLeaseRollbackEventAndReservation 及并发租约测试；待真实多实例并发。|
|AC55|缺冻结PARAM或仅有小时桶|相应能力不假报正常、不用示例上线，分钟跑飞按受限处理|本地通过|candidateStrategyCannotCreateMerchantRoiAdviceOrEffectiveBusinessTime、分钟短窗测试。|
|AC56|旧关闭及旧授权迁移|映射用户暂停；不明意图待核对，旧授权不得静默复活|待联调|oldPolicyDefaultsDoNotAuthorizeAnyNewAction；待旧库迁移样本核对，不对生产库执行迁移。|

## 联调及上线门槛

1. 隔离 MySQL 验证库运行 PlanInsightsStoreIT；测试 Redis 与两个应用实例并发提交同一凭证及冲突版本，核对一次消费、过期、额度与落库。
2. 分开确认商品全域和直播全域的字段、分钟覆盖、成交成熟与可写动作；不把商品案例权限外推给直播。以只读、移除、到期、转投和跨租户身份检查两个新标签的计划、账户、日期、指标和拒绝结果。
3. 用已有真实操作的脱敏请求 ID、核实时间、平台状态、独立任务、去重计数和历史规则核对失败、未知、迟到及跨日。需要新的真实动作时应另获明确授权。
4. 补齐证据后再评估上线；上线后观察状态解释、待办完成与数据新鲜度，不把访问量或普通 ROI 变化当作增量收益。
