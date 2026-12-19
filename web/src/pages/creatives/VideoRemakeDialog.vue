<template>
  <el-dialog :model-value="true" title="爆款复刻" width="min(1080px, calc(100vw - 32px))" append-to-body
    class="remake-dialog" align-center :close-on-click-modal="false" :close-on-press-escape="!busy && !rightsAgreementOpen && !coverPreviewOpen" :show-close="!busy"
    @close="emit('close')">
    <div class="remake-workspace">
      <div class="remake-toolbar">
        <div class="remake-nav" role="group" aria-label="复刻工作台">
          <button type="button" :aria-pressed="panel === 'new'" :disabled="busy" @click="newTask">
            <AssetIcon name="plus" /> 新建复刻
          </button>
          <button type="button" :aria-pressed="panel !== 'new'" :disabled="busy" @click="history">
            <AssetIcon name="clock" /> 任务记录
          </button>
        </div>
        <router-link v-if="capability?.availablePoints != null && !busy" class="remake-balance" :to="pointsRoute" @click="emit('close')">
          <AssetIcon name="sparkle" />
          {{ capability.availablePoints < 0 ? '欠' : '剩余' }} {{ formatPoints(Math.abs(capability.availablePoints)) }} 积分
        </router-link>
      </div>

      <div v-if="panel === 'new'" class="remake-grid">
        <div class="remake-main">
          <div v-if="capabilityLoading" class="remake-empty" role="status">正在检查套餐与复刻服务…</div>

          <section v-else-if="!sourceMatchingReady" class="remake-access">
            <span class="remake-access-icon"><AssetIcon :name="capability?.subscribed === false ? 'video' : 'info-line'" /></span>
            <h3>{{ capability?.subscribed === false ? '开通套餐后即可开始复刻' : '复刻服务暂不可用' }}</h3>
            <p v-if="capabilityError" role="alert">{{ capabilityError }}</p>
            <p v-else-if="capability?.subscribed === false">参考原视频的镜头节奏，替换目标商品，生成可保存到素材库的新视频。</p>
            <p v-else>服务恢复后可以继续新建复刻，已有任务可在任务记录中查看。</p>
            <router-link v-if="capability?.subscribed === false" class="el-button el-button--primary remake-cta"
              to="/subscription" @click="emit('close')">查看套餐</router-link>
            <el-button v-else type="primary" @click="loadCapability">重新检查</el-button>
          </section>

          <form v-else class="remake-form" @submit.prevent="continueSetup">
            <ol class="remake-steps" aria-label="准备素材的步骤">
              <li v-for="(item, index) in setupSteps" :key="item" :class="{ current: setupStep === index }">
                <button type="button" :aria-current="setupStep === index ? 'step' : undefined"
                  :disabled="busy || index > furthestStep" @click="goToStep(index)">
                  <span>{{ index + 1 }}</span>{{ item }}
                </button>
              </li>
            </ol>

            <div v-if="setupStep === 0" class="remake-step-body">
              <h3>参考视频</h3>
              <p class="remake-muted">选择要参考镜头、构图和节奏的视频。</p>
              <div class="remake-source-switch" role="group" aria-label="参考视频来源">
                <button type="button" :aria-pressed="referenceSource === 'upload'" :disabled="busy" @click="switchReferenceSource('upload')">本地上传</button>
                <button type="button" :aria-pressed="referenceSource === 'link'" :disabled="busy" @click="switchReferenceSource('link')">粘贴链接</button>
              </div>
              <template v-if="referenceSource === 'upload'">
                <RemakeFilePicker kind="video" label="上传或拖入参考视频" :file="reference?.file" :disabled="busy"
                  :allow-trim="isHappyWan" :max-video-mb="useMuse ? 50 : 200"
                  :approval-required="!rights" @blocked="promptReferenceRights" @change="selectReference"
                  @metadata="referenceMetadata = $event" />
                <p v-if="referenceError || fieldError('reference')" class="remake-error" role="alert">{{ referenceError || fieldError('reference') }}</p>
                <p v-else-if="referenceMetadata === null" class="remake-muted">当前浏览器无法预览，上传后会校验视频规格。</p>
                <details class="remake-video-requirements">
                  <summary>查看视频要求</summary>
                  <p v-if="isHappyWan">原片可超过 120 秒，请选取 4–120 秒的片段。分辨率不超过 4K；成片可选横屏或竖屏。</p>
                  <ul v-else>
                    <li>横屏 16:9 · 1280 × 720 至 2560 × 1440</li>
                    <li>竖屏 9:16 · 720 × 1280 至 1440 × 2560</li>
                  </ul>
                </details>
              </template>
              <div v-else class="remake-link-import">
                <label>抖音视频链接
                  <input v-model.trim="referenceLinkUrl" type="text" inputmode="url" :disabled="busy"
                    placeholder="粘贴抖音分享内容或视频链接，例如 v.douyin.com/… 或 douyin.com/video/…" @paste="handleReferenceLinkPaste">
                </label>
                <select v-if="linkChoices.length > 1" v-model="referenceLinkUrl" :disabled="busy" aria-label="选择参考视频">
                  <option disabled value="">请选择一条作品</option>
                  <option v-for="url in linkChoices" :key="url" :value="url">{{ url }}</option>
                </select>
                <template v-if="isHappyWan">
                  <el-button v-if="!linkPreview" :loading="linkBusy" :disabled="!rights || !bindingId || !extractedReferenceLinkUrl || busy" @click="previewLink">
                    {{ linkBusy ? '正在获取视频' : '获取并预览' }}
                  </el-button>
                  <video v-else class="remake-link-preview" :src="linkPreview" controls controlslist="nodownload" @contextmenu.prevent playsinline preload="metadata"></video>
                </template>
                <p class="remake-muted">{{ extractedReferenceLinkUrl ? '已识别链接：' + extractedReferenceLinkUrl : '支持抖音分享短链或视频页链接，也可直接粘贴整段抖音分享文案，会自动提取其中的视频链接；仅支持公开视频。提交时由服务端下载并校验视频规格；链接无法访问、视频私密或已删除时会在此提示，请更换链接或改用本地上传。' }}</p>
                <p v-if="referenceError || fieldError('reference')" class="remake-error" role="alert">{{ referenceError || fieldError('reference') }}</p>
                <p v-else-if="referenceLinkAssetId && referenceMetadata" class="remake-muted" role="status">已获取参考视频：{{ referenceMetadata.width }} × {{ referenceMetadata.height }} · {{ Math.round(referenceMetadata.duration) }} 秒（来源：抖音）</p>
              </div>
              <div class="remake-rights-row">
                <label class="remake-check"><input ref="referenceRights" v-model="rights" type="checkbox" :disabled="busy"
                  :aria-describedby="fieldError('rights') ? 'remake-video-rights-error' : undefined">我已阅读并同意协议，确认有权使用此参考视频<template v-if="productPeopleSupported">及本次使用的商品图</template></label>
                <button type="button" class="remake-agreement-link" aria-haspopup="dialog" :disabled="busy"
                  @click="rightsAgreementOpen = true">《素材授权与责任协议》</button>
              </div>
              <p v-if="fieldError('rights')" id="remake-video-rights-error" class="remake-error" role="alert">{{ fieldError('rights') }}</p>
            </div>

            <div v-else-if="setupStep === 1" class="remake-step-body">
              <h3>替换目标商品</h3>
              <div class="remake-row">
                <label>千川账户
                  <select v-model="bindingId" :disabled="busy || accountsLoading">
                    <option value="">请选择</option>
                    <option v-for="account in activeAccounts" :key="account.accountId" :value="account.accountId">{{ account.accountName }}</option>
                  </select>
                </label>
                <label>抖音账号
                  <select v-model="awemeId" :disabled="busy || !bindingId">
                    <option value="">请选择</option>
                    <option v-for="aweme in awemes" :key="aweme.awemeId" :value="aweme.awemeId">{{ aweme.name }}</option>
                  </select>
                </label>
              </div>
              <p v-if="fieldError('account')" class="remake-error" role="alert">{{ fieldError('account') }}</p>
              <div v-if="accountsError" class="remake-inline-error" role="alert">
                {{ accountsError }}<el-button link type="primary" @click="loadAccounts">重新加载</el-button>
              </div>
              <router-link v-else-if="!accountsLoading && !activeAccounts.length" class="remake-link" to="/accounts?tab=oauth"
                @click="emit('close')">去绑定千川账户</router-link>
              <div v-else-if="bindingId && !awemes.length" class="remake-muted">该千川账户暂无可用抖音账号。</div>

              <div v-if="awemeId" class="remake-catalog">
                <div class="remake-card-title">
                  <strong>目标商品</strong>
                  <span v-if="selectedProduct">已选 {{ selectedProduct.name }}</span>
                </div>
                <div class="remake-search">
                  <input v-model="keyword" type="search" aria-label="搜索目标商品" placeholder="商品名称 / ID" :disabled="busy"
                    @keydown.enter.prevent="searchProducts">
                  <el-button :loading="productsLoading" :disabled="busy" @click="searchProducts">搜索</el-button>
                </div>
                <p v-if="productsError" class="remake-error" role="alert">{{ productsError }}</p>
                <div v-if="products.length" class="remake-products" :aria-busy="productsLoading">
                  <button v-for="product in products" :key="product.qcProductId" type="button" class="remake-product"
                    :aria-pressed="selectedProduct?.qcProductId === product.qcProductId"
                    :disabled="busy || productsLoading" @click="selectedProduct = product">
                    <span class="remake-product-image"><img v-if="product.imageUrl" :src="product.imageUrl" alt="" loading="lazy"><AssetIcon v-else name="image" /></span>
                    <span class="remake-product-meta"><strong :title="product.name">{{ product.name }}</strong><small>{{ product.qcProductId }}</small></span>
                    <AssetIcon v-if="selectedProduct?.qcProductId === product.qcProductId" name="check" />
                  </button>
                </div>
                <p v-else-if="productsLoading" class="remake-muted" role="status">正在加载商品…</p>
                <p v-else-if="!productsError" class="remake-muted" role="status">没有符合条件的商品。</p>
                <p v-if="fieldError('product')" class="remake-error" role="alert">{{ fieldError('product') }}</p>
                <nav v-if="productTotalPages > 0" class="remake-pager" aria-label="商品分页">
                  <div class="remake-pager-pages">
                    <el-button link class="remake-pager-arrow remake-pager-prev" aria-label="上一页"
                      :disabled="busy || productPage <= 1 || productsLoading" @click="loadProducts(productPage - 1)">
                      <AssetIcon name="chevron-right" />
                    </el-button>
                    <span aria-live="polite">{{ productPage }}/{{ productTotalPages }}</span>
                    <el-button link class="remake-pager-arrow" aria-label="下一页"
                      :disabled="busy || productPage >= productTotalPages || productsLoading" @click="loadProducts(productPage + 1)">
                      <AssetIcon name="chevron-right" />
                    </el-button>
                  </div>
                  <div v-if="productTotalPages > 1" class="remake-pager-jump">
                    <input v-model="productPageInput" type="text" inputmode="numeric" placeholder="页码" aria-label="跳转到第几页"
                      :disabled="busy || productsLoading" :aria-invalid="!!productPageError"
                      :aria-describedby="productPageError ? 'remake-page-error' : undefined"
                      @input="productPageError = ''" @keydown.enter.prevent="jumpToProductPage">
                    <el-button native-type="button" :disabled="busy || productsLoading || !productPageInput.trim()" @click="jumpToProductPage">跳转</el-button>
                  </div>
                  <p v-if="productPageError" id="remake-page-error" class="remake-error remake-pager-error" role="alert">{{ productPageError }}</p>
                </nav>
              </div>
            </div>

            <div v-else class="remake-step-body">
              <div v-if="isHappyWan" class="remake-direction">
                <label>复刻方式
                  <select v-model="remake.mode" :disabled="busy">
                    <option value="auto">跟随原片</option><option value="edit">原片换品</option>
                    <option value="reference">只学拍法</option><option value="idea">只借创意</option>
                    <option value="montage" :disabled="useCustomPortrait">商品图卡点</option>
                  </select>
                </label>
                <label>声音
                  <select v-model="remake.audio" :disabled="busy">
                    <option value="auto">{{ followsSource ? '跟随原片' : '按剧情判断' }}</option><option value="native" :disabled="remake.mode === 'montage'">原生同期声</option>
                    <option value="narration">独立旁白</option><option value="silent">静音</option>
                  </select>
                </label>
                <div v-if="followsSource && remake.audio !== 'silent'" class="remake-wide source-sound">
                  <label><input v-model="remake.reuseMusic" type="checkbox" :disabled="busy">保留原配乐，已获剪辑及广告商用授权</label>
                  <label v-if="remake.reuseMusic"><input v-model="remake.reuseSinging" type="checkbox" :disabled="busy">保留歌曲演唱，已获原唱录音剪辑及广告商用授权</label>
                  <label><input v-model="remake.reuseVoice" type="checkbox" :disabled="busy">沿用原片音色，已获本人授权用于声音复刻及广告投放</label>
                  <p class="remake-muted">只替换旁白内容。未勾选或无法提取的声音将按原片节奏另配。</p>
                </div>
                <label class="remake-wide">补充要求（可选）
                  <input v-model.trim="remake.instruction" maxlength="1000" :disabled="busy" placeholder="例如：保留开头的误会，最后再揭晓">
                </label>
                <details class="remake-wide" :open="(referenceMetadata?.duration ?? 0) > 120.02 || !!rangeError">
                  <summary>选段、画幅和时长</summary>
                  <p v-if="referenceMetadata" class="remake-muted">原片 {{ referenceMetadata.duration.toFixed(1) }} 秒，请选取 4–120 秒；成片默认跟随选段。</p>
                  <div class="remake-direction">
                    <label>原片起点（秒）<input v-model.number="remake.start" type="number" min="0" :max="referenceMetadata?.duration" step="0.1" :disabled="busy" placeholder="0"></label>
                    <label>原片终点（秒）<input v-model.number="remake.end" type="number" min="4" :max="referenceMetadata?.duration" step="0.1" :disabled="busy" placeholder="到结尾"></label>
                    <label>成片画幅<select v-model="remake.orientation" :disabled="busy">
                      <option value="source">跟随原片</option><option value="portrait">竖屏 9:16</option><option value="landscape">横屏 16:9</option>
                    </select></label>
                    <label>成片时长（秒）<input v-model.number="remake.seconds" type="number" min="4" max="120" :disabled="busy" placeholder="跟随选段"></label>
                  </div>
                </details>
                <p v-if="fieldError('options')" class="remake-error remake-wide" role="alert">{{ fieldError('options') }}</p>
              </div>
              <h3>{{ isHappyWan ? '人物设置' : '替换人物' }}<template v-if="productPeopleSupported">（可选）</template></h3>
              <div v-if="isHappyWan" class="remake-person-options">
                <label class="remake-person-option"><input v-model="portraitMode" type="radio" value="auto" :disabled="busy">自动选角</label>
                <label class="remake-person-option"><input v-model="portraitMode" type="radio" value="replace"
                  :disabled="busy || remake.mode === 'montage'">使用自选人像</label>
                <label class="remake-person-option"><input v-model="portraitMode" type="radio" value="none" :disabled="busy">不出镜</label>
                <p class="remake-person-hint">{{ remake.mode === 'montage' ? '商品图卡点不支持指定演员。'
                  : useCustomPortrait ? '上传已获授权的成年人像，作为独立角色参考。商品图卡点不支持自选人像。'
                  : portraitMode === 'none' ? '只展示商品与环境，不安排人物出镜。' : '按剧情决定是否出镜，不复用原片人物身份。' }}</p>
              </div>
              <div v-else-if="productPeopleSupported" class="remake-person-options">
                <label class="remake-person-option">
                  <input v-model="useCustomPortrait" type="checkbox" :disabled="busy">
                  <span>使用自选人像</span>
                </label>
                <p class="remake-person-hint">不上传时优先使用商品图中的模特。没有模特时，按参考视频中的角色生成表演者。</p>
              </div>
              <template v-if="!productPeopleMode">
                <RemakeFilePicker v-if="usePhotoPortrait" kind="image" label="上传已授权的成年人像" :file="portraitImage?.file"
                  :disabled="busy" @change="selectPortrait" />
                <template v-else>
                  <div class="remake-row">
                    <label>方舟预置虚拟人像 ID<input v-model.trim="portraitId" placeholder="asset-…" maxlength="136" :disabled="busy"></label>
                    <label>人物名称<input v-model.trim="portraitName" placeholder="输入人像名称" maxlength="80" :disabled="busy"></label>
                  </div>
                  <a class="remake-link" href="https://ark.volcengine.com/region:cn-beijing/docs/avatar-library"
                    target="_blank" rel="noopener noreferrer">查看方舟虚拟人像库 <AssetIcon name="chevron-right" /></a>
                </template>
                <p v-if="fieldError('portrait')" class="remake-error" role="alert">{{ fieldError('portrait') }}</p>
              </template>
              <template v-if="portraitTermsRequired">
                <div class="remake-rights-row">
                  <label class="remake-check"><input v-model="portraitTerms" type="checkbox" :disabled="busy"
                    :aria-describedby="fieldError('portraitTerms') ? 'remake-portrait-rights-error' : undefined">我已阅读并同意协议，{{ portraitTermsLabel }}</label>
                  <button type="button" class="remake-agreement-link" aria-haspopup="dialog" :disabled="busy"
                    @click="rightsAgreementOpen = true">《素材授权与责任协议》</button>
                </div>
                <p v-if="fieldError('portraitTerms')" id="remake-portrait-rights-error" class="remake-error" role="alert">{{ fieldError('portraitTerms') }}</p>
              </template>
            </div>

            <p v-if="setupError" class="remake-inline-error" role="alert">{{ setupError }}</p>
            <div v-if="uploadProgress" class="remake-upload-progress" role="status">
              <span>{{ uploadProgress.label }}</span>
              <el-progress :percentage="uploadProgress.percent" :aria-label="uploadProgress.label" />
            </div>
            <div class="remake-actions">
              <el-button v-if="setupStep > 0" :disabled="busy" @click="goToStep(setupStep - 1)">上一步</el-button>
              <el-button native-type="submit" type="primary" class="remake-submit" :loading="busy"
                :disabled="(setupStep === 0 && !rights) || (setupStep === 2 && portraitTermsRequired && !portraitTerms)">{{ setupStep < 2 ? '下一步' : '开始复刻' }}</el-button>
            </div>
          </form>
        </div>

        <aside class="remake-sidebar" aria-label="复刻流程与成片设置">
          <section class="remake-side-card">
            <h3>复刻流程</h3>
            <ol class="remake-workflow">
              <li><span><AssetIcon name="video" /></span><div><strong>准备素材</strong><small>参考视频、目标商品与可选人像</small></div></li>
              <li><span><AssetIcon name="note" /></span><div><strong>后台生成</strong><small>自动生成分镜并核对成片规格</small></div></li>
              <li><span><AssetIcon name="sparkle" /></span><div><strong>生成与入库</strong><small>生成后预览，合适即可保存</small></div></li>
            </ol>
          </section>
          <section class="remake-side-card remake-summary">
            <h3>成片设置</h3>
            <dl>
              <div><dt>画幅</dt><dd>{{ expectedOutput ? orientationLabel(expectedOutput) : '跟随原视频' }}</dd></div>
              <div><dt>时长</dt><dd>{{ expectedOutput ? expectedOutput.duration_seconds + ' 秒' : '跟随原视频' }}</dd></div>
              <div><dt>分辨率</dt><dd>{{ expectedOutput ? resolutionLabel(expectedOutput) : capability?.sourceMatchingHd === false ? '720p' : '匹配原视频' }}</dd></div>
              <div v-if="selectedProduct"><dt>目标商品</dt><dd>{{ selectedProduct.name }}</dd></div>
            </dl>
            <p v-if="balanceWarning" class="remake-error" role="status">{{ balanceWarning }}</p>
            <p v-else-if="sourceMatchingReady" class="remake-muted">分析后自动生成，交付后按实际成片扣分。</p>
          </section>
        </aside>
      </div>

      <section v-else-if="panel === 'history'" class="remake-history">
        <div class="remake-history-bar">
          <label><span class="remake-sr-only">搜索任务</span><input v-model="historyQuery" type="search" placeholder="搜索商品名称或任务 ID"></label>
          <label><span class="remake-sr-only">任务状态</span><select v-model="historyFilter"><option value="all">全部状态</option><option value="running">处理中</option><option value="completed">成片已就绪</option><option value="failed">复刻失败</option></select></label>
          <el-button :loading="historyLoading" @click="history"><AssetIcon name="refresh" />刷新</el-button>
        </div>
        <p v-if="historyError" class="remake-error" role="alert">{{ historyError }}</p>
        <div v-if="historyLoading && !tasks.length" class="remake-empty" role="status">正在加载任务…</div>
        <div v-else-if="!filteredTasks.length && !historyError" class="remake-empty">
          <AssetIcon name="folder" /><strong>{{ tasks.length ? '没有符合条件的任务' : '暂无复刻任务' }}</strong>
          <el-button v-if="!tasks.length" type="primary" plain @click="newTask">新建复刻</el-button>
        </div>
        <ul v-else-if="filteredTasks.length" class="remake-history-list">
          <li v-for="item in filteredTasks" :key="item.id">
            <span class="remake-task-icon"><AssetIcon name="video" /></span>
            <div class="remake-history-name"><strong>{{ item.product }}</strong><small>{{ formatDate(item.createdAt) }} <template v-if="item.assetId">· 已入库</template></small></div>
            <span class="remake-status" :data-tone="taskTone(item.phase)">{{ phaseLabel(item.phase) }}</span>
            <el-button link type="primary" @click="openTask(item.id, item)">{{ taskAction(item.phase) }} <AssetIcon name="chevron-right" /></el-button>
          </li>
        </ul>
      </section>

      <section v-else class="remake-task" :class="{ 'remake-task--with-gallery': progressStage && task?.productImageUrls?.length }">
        <div class="remake-task-header">
          <el-button link :disabled="busy" @click="history"><AssetIcon name="arrow-left" />返回任务列表</el-button>
          <span v-if="task" class="remake-muted">任务 ID {{ task.id }}</span>
        </div>
        <div v-if="taskLoading && !task" class="remake-empty" role="status">正在加载任务详情…</div>
        <template v-if="task">
          <div class="remake-task-title"><h3>{{ task.product }}</h3>
            <span class="remake-status" :data-tone="taskTone(task.phase)" role="status">{{ phaseLabel(task.phase) }}</span>
          </div>
          <details v-if="!failedTask && (task.consistencyIssues?.length || task.auditIssues?.length || task.generationWarnings?.length || task.shotRetries?.length)"
            class="remake-details">
            <summary>查看详情</summary>
            <section v-if="task.consistencyIssues?.length" class="remake-ad-notices">
              <h3>成片一致性检查未通过</h3>
              <ul><li v-for="issue in task.consistencyIssues" :key="issue">{{ issue }}</li></ul>
            </section>
            <section v-if="task.auditIssues?.length" class="remake-ad-notices">
              <h3>与商品事实矛盾（未通过）</h3>
              <ul><li v-for="issue in task.auditIssues" :key="issue">{{ issue }}</li></ul>
            </section>
            <section v-if="task.generationWarnings?.length" class="remake-ad-notices">
              <h3>生成提示</h3>
              <ul><li v-for="warning in task.generationWarnings" :key="warning">{{ warning }}</li></ul>
            </section>
            <section v-if="task.shotRetries?.length" class="remake-ad-notices">
              <h3>分镜重试</h3>
              <ul><li v-for="retry in task.shotRetries" :key="retry.shot">
                第 {{ retry.shotIndex }} 分镜（{{ retryReasonLabel(retry.reason) }}），{{ retryStatusLabel(retry.status) }}。
              </li></ul>
            </section>
          </details>

          <div v-if="task.phase === 'SUCCEEDED'" class="remake-result">
            <div class="remake-result-screen">
              <video controlslist="nodownload" @contextmenu.prevent v-if="task.videoUrl" :key="previewVersion" class="remake-preview" :src="task.videoUrl" :poster="task.coverUrl" controls
                playsinline preload="metadata" aria-label="成片预览" @error="previewFailed = true" />
              <span v-else class="remake-muted">预览暂不可用</span>
            </div>
            <div class="remake-result-info">
              <h3>{{ task.plan?.title || '复刻成片' }}</h3>
              <p v-if="task.plan?.sound_summary" class="remake-muted">{{ task.plan.sound_summary }}</p>
              <p class="remake-muted">{{ formatDate(task.createdAt) }}<template v-if="task.outputSpec"> · {{ orientationLabel(task.outputSpec) }} · {{ task.outputSpec.duration_seconds }} 秒 · {{ resolutionLabel(task.outputSpec) }}</template></p>
              <template v-if="task.coverUrl">
                <button type="button" class="remake-cover-trigger" aria-haspopup="dialog" @click="coverPreviewOpen = true">
                  <img @contextmenu.prevent :src="task.coverUrl" alt="" />
                  <span>预览封面</span>
                </button>
                <el-dialog v-model="coverPreviewOpen" title="成片封面" width="min(760px, calc(100vw - 32px))" append-to-body align-center>
                  <img @contextmenu.prevent v-if="coverPreviewOpen" class="remake-cover-full" :src="task.coverUrl" alt="复刻成片封面" />
                </el-dialog>
              </template>
              <p v-if="task.assetId" class="remake-saved"><AssetIcon name="check-circle" />已保存到素材库</p>
              <p v-if="previewFailed" class="remake-error" role="alert">预览加载失败，请刷新成片。</p>
              <div class="remake-result-actions">
                <el-button type="primary" :disabled="!task.videoUrl || !!task.assetId" :loading="busy" @click="save">
                  保存到素材库
                </el-button>
                <el-button :loading="taskLoading" :disabled="busy" @click="refreshTask">刷新成片</el-button>
              </div>
              <p v-if="taskError" class="remake-error" role="alert">{{ taskError }}</p>
            </div>
          </div>

          <section v-else class="remake-progress-card" aria-label="任务进度">
            <div v-if="progressStage" class="remake-progress-ring" :data-stage="progressStage" role="progressbar"
              aria-label="复刻阶段进度" :aria-valuemin="1" :aria-valuemax="progressStages.length" :aria-valuenow="progressStage"
              :aria-valuetext="`第 ${progressStage} 阶段，共 ${progressStages.length} 个阶段`">
              <strong>{{ progressStage }}<span>/{{ progressStages.length }}</span></strong>
              <small>阶段</small>
            </div>
            <span v-else class="remake-task-icon"><AssetIcon name="info-line" /></span>
            <div class="remake-progress-content">
              <h3 aria-live="polite">{{ taskProgress }}</h3>
              <p v-if="failedTask && task.stage === 'source_incompatible'" class="remake-muted">
                选段不适合直接复刻。请检查人物、标识和画幅，或更换选段。未发起视频生成。
              </p>
              <div v-if="task.plan?.script" class="remake-plan">
                <p v-if="task.plan.hook">{{ task.plan.hook }}</p>
                <p v-if="task.plan.product_action">{{ task.plan.product_action }}</p>
                <details><summary>展开分镜</summary>{{ task.plan.script }}</details>
              </div>
              <p v-if="task.quote" class="remake-muted">预计 {{ formatPoints(task.quote.points) }} 积分，交付后按实际用量结算。</p>
              <p v-if="progressStage && !legacyPreviewQuote" class="remake-muted">可关闭弹窗，稍后从任务记录查看进度。</p>
              <p v-if="taskError" class="remake-error" role="alert">{{ taskError }}</p>
              <div class="remake-progress-actions">
                <el-button v-if="legacyPreviewQuote" type="primary" :loading="busy" :disabled="taskLoading" @click="startLegacyPreview">开始生成</el-button>
                <el-button v-if="inProgress.has(task.phase)" :loading="taskLoading" :disabled="busy" @click="refreshTask">刷新状态</el-button>
                <el-button v-else-if="resumableStage(task.stage)" type="primary" :loading="busy" @click="resumeCheckpoint">
                  {{ referenceRepairAvailable(task.stage) ? '修复参考图并继续' : '从审核断点继续' }}
                </el-button>
                <el-button v-else :disabled="busy" @click="newTask">新建复刻</el-button>
              </div>
            </div>
          </section>

          <section v-if="task.productImageUrls?.length" class="remake-task-gallery" aria-label="商品参考图">
            <h3>商品参考图</h3>
            <div class="remake-task-gallery-images">
              <el-image v-for="(url, index) in task.productImageUrls" :key="url" :src="url"
                :alt="`${task.product} · 商品图 ${index + 1}`" :preview-src-list="task.productImageUrls"
                :initial-index="index" fit="contain" referrerpolicy="no-referrer" preview-teleported>
                <template #error><span class="remake-task-gallery-placeholder" role="img" aria-label="图片暂不可用"><AssetIcon name="image" /></span></template>
              </el-image>
            </div>
          </section>
        </template>
        <div v-else-if="taskError" class="remake-inline-error" role="alert">
          {{ taskError }}<el-button link type="primary" @click="refreshTask">重试</el-button>
        </div>
      </section>
    </div>

    <el-dialog v-model="rightsAgreementOpen" title="素材授权与责任协议" width="min(560px, calc(100vw - 32px))"
      class="remake-agreement-dialog" append-to-body align-center>
      <div class="remake-agreement-content">
        <section>
          <h3>参考视频授权</h3>
          <p>商家须对参考视频及其中使用的音乐、画面等素材享有合法权利，或事先取得权利人的有效授权。授权范围须涵盖本次上传、AI 分析、编辑、复刻及成片的商业使用和广告投放。</p>
        </section>
        <section>
          <h3>人物肖像与声音授权</h3>
          <p>使用可识别真人的肖像或声音前，商家须向本人告知 AI 生成、编辑及广告投放等用途，并取得相应授权。涉及编辑人脸、人声等生物识别信息的，须依法取得本人的单独同意。使用预置虚拟人像的，须遵守相应许可条款。</p>
          <p v-if="productPeopleSupported">商品图中的模特亦须取得用于 AI 生成和商业广告投放的肖像授权。</p>
        </section>
        <section>
          <h3>责任承担</h3>
          <p><strong>因商家未经授权、超出授权范围或违法使用素材及成片引发的纠纷，由商家依法处理并承担相应法律责任。</strong>拾个向提供视频生成与复刻技术服务，依法履行平台义务并承担相应责任。</p>
        </section>
      </div>
      <template #footer><el-button type="primary" @click="rightsAgreementOpen = false">返回确认</el-button></template>
    </el-dialog>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue';
import { ElMessageBox } from 'element-plus';
import { useQueryClient } from '@tanstack/vue-query';
import { pointsBalanceWarning } from '@/features/billing/billingApi';
import { storeToRefs } from 'pinia';
import { useAdvertisingAccountsStore } from '@/stores/advertisingAccounts';
import { creationProducts, type CreationProduct } from '@/features/delivery/creationApi';
import {
  createRemake, confirmTemplateRemake, getRemake, getRemakeCapability, getRemakeResumeQuote, resumeRemake, importRemakeLink, listRemakes, saveRemake, uploadRemakeMedia,
  type RemakeCapability, type RemakeTask, type RemakeUpload, type RemakeVideoSpec,
} from '@/features/creative/videoRemakeApi';
import AssetIcon from './AssetIcon.vue';
import RemakeFilePicker from './RemakeFilePicker.vue';

const emit = defineEmits<{ close: []; saved: [] }>();
const advertising = useAdvertisingAccountsStore();
const { accounts, accountId, loading: accountsLoading, error: accountsError } = storeToRefs(advertising);
const activeAccounts = computed(() => accounts.value.filter(account => account.status === 'ACTIVE'));
const bindingId = ref(''), awemeId = ref('');
const selectedAccount = computed(() => activeAccounts.value.find(account => account.accountId === bindingId.value));
const awemes = computed(() => selectedAccount.value?.awemes ?? []);
const products = ref<CreationProduct[]>([]), selectedProduct = ref<CreationProduct>();
const keyword = ref(''), productPage = ref(1), productTotalPages = ref(0), productsLoading = ref(false), productsError = ref('');
const productPageInput = ref(''), productPageError = ref('');
let productQuery = '';

const reference = ref<RemakeUpload>(), portraitImage = ref<RemakeUpload>();
const referenceSource = ref<'upload' | 'link'>('upload');
const referenceLinkUrl = ref('');
const douyinHosts = new Set(['v.douyin.com', 'www.douyin.com', 'douyin.com', 'www.iesdouyin.com', 'iesdouyin.com']);
const linkChoices = ref<string[]>([]);
function extractDouyinShareUrls(text: string) {
  const matches = new Set<string>();
  const links = text.matchAll(/https?:\/\/[^\s"'<>，。；、！？]+|(?<![\w./@:-])(?:v\.douyin\.com|(?:www\.)?(?:douyin|iesdouyin)\.com)\/[^\s"'<>，。；、！？]+/gi);
  for (const [link] of links) {
    const candidate = link.replace(/[)\]}.,;:!?）】》]+$/, '');
    try {
      const url = new URL(/^https?:\/\//i.test(candidate) ? candidate : `https://${candidate}`);
      if (!douyinHosts.has(url.hostname) || url.username || url.password || url.port || url.pathname === '/') continue;
      url.protocol = 'https:';
      if (url.hostname === 'v.douyin.com' || /^\/(?:share\/)?video\/\d+\/?$/.test(url.pathname))
        matches.add(url.origin + url.pathname);
    } catch { /* Continue with the next URL in the share text. */ }
  }
  return [...matches];
}
const extractedReferenceLinkUrl = computed(() => {
  const links = extractDouyinShareUrls(referenceLinkUrl.value);
  return links.length === 1 ? links[0] : '';
});
function handleReferenceLinkPaste(event: ClipboardEvent) {
  const choices = extractDouyinShareUrls(event.clipboardData?.getData('text') ?? '');
  linkChoices.value = choices;
  if (choices.length > 1) {
    event.preventDefault();
    referenceLinkUrl.value = '';
    return;
  }
  const extracted = choices[0];
  if (!extracted) return;
  event.preventDefault();
  referenceLinkUrl.value = extracted;
}
const referenceLinkAssetId = ref('');
const referenceMetadata = ref<{ duration: number; width: number; height: number } | null>();
const referenceError = computed(() => {
  const media = referenceMetadata.value;
  if (!media) return '';
  if (isHappyWan.value && media.duration < 3.98) return '参考视频至少需要 4 秒。';
  if (!isHappyWan.value && (media.duration < 3.98 || media.duration > 120.02)) return '参考视频时长须为 4 至 120 秒。';
  if (isHappyWan.value) return media.width * media.height > 3840 * 2160 ? '参考视频不能超过 4K。' : '';
  const shortEdge = Math.min(media.width, media.height), longEdge = Math.max(media.width, media.height);
  if (shortEdge < 720 || shortEdge > 1440 || longEdge > 2560 || Math.abs(longEdge / shortEdge - 16 / 9) > .005) {
    return '参考视频须为横屏 16:9 或竖屏 9:16，分辨率须在 720p 至 1440p 内。';
  }
  return '';
});
const invalidShareLink = '请粘贴包含抖音视频链接的分享内容。';
const linkFormatError = computed(() => referenceLinkUrl.value.trim() && !extractedReferenceLinkUrl.value
  ? invalidShareLink : '');
const referenceRights = ref<HTMLInputElement>();
const portraitId = ref(''), portraitName = ref('');
const portraitMode = ref<'auto' | 'replace' | 'none'>('auto');
const useCustomPortrait = computed({
  get: () => portraitMode.value === 'replace',
  set: (value: boolean) => { portraitMode.value = value ? 'replace' : 'auto'; },
});
const rights = ref(false), portraitTerms = ref(false);
const rightsAgreementOpen = ref(false);
const setupSteps = computed(() => ['参考视频', '目标商品', isHappyWan.value ? '复刻设置' : '替换人物']);
const setupStep = ref(0), furthestStep = ref(0);
const setupIssue = ref<{ field: string; message: string }>();
const setupError = ref('');
const uploadProgress = ref<{ label: string; percent: number }>();
let requestId = crypto.randomUUID();

const capability = ref<RemakeCapability>(), capabilityLoading = ref(true), capabilityError = ref('');
const useKling = computed(() => capability.value?.kling4Available === true);
const useMuse = computed(() => capability.value?.museAvailable === true);
const isHappyWan = computed(() => capability.value?.modelProfile === 'happywan_remake_v1');
const remake = ref({ mode: 'auto', audio: 'auto', orientation: 'source', instruction: '',
  reuseMusic: false, reuseVoice: false, reuseSinging: false,
  start: '' as number | '', end: '' as number | '', seconds: '' as number | '' });
const followsSource = computed(() => !['idea', 'montage'].includes(remake.value.mode));
watch(rights, (allowed) => {
  if (!allowed) remake.value.reuseMusic = remake.value.reuseVoice = remake.value.reuseSinging = false;
}, { flush: 'sync' });
const linkPreview = ref<string>();
const linkBusy = ref(false);
let importId = crypto.randomUUID(), linkRevision = 0;
watch([referenceLinkUrl, referenceSource, reference, bindingId], () => {
  importId = crypto.randomUUID();
  ++linkRevision;
  linkPreview.value = undefined;
  linkBusy.value = false;
  referenceLinkAssetId.value = '';
  if (referenceSource.value === 'link') referenceMetadata.value = undefined;
  remake.value.start = remake.value.end = '';
  remake.value.reuseMusic = remake.value.reuseVoice = remake.value.reuseSinging = false;
}, { flush: 'sync' });
watch(remake, () => {
  if (!followsSource.value || remake.value.audio === 'silent') remake.value.reuseMusic = remake.value.reuseVoice = false;
  if (!remake.value.reuseMusic) remake.value.reuseSinging = false;
  requestId = crypto.randomUUID();
  if (remake.value.mode === 'montage' && remake.value.audio === 'native') remake.value.audio = 'auto';
  if (setupIssue.value?.field === 'options') setupIssue.value = undefined;
}, { deep: true });
const rangeError = computed(() => {
  if (!isHappyWan.value) return '';
  const { start, end, seconds } = remake.value;
  const duration = referenceMetadata.value?.duration;
  const stop = end === '' ? duration : end;
  if (Number(start) < 0 || (stop != null && ((duration != null && stop > duration + .02)
      || stop - Number(start) < 3.98 || stop - Number(start) > 120.02)))
    return '请在原片范围内选取 4–120 秒，长视频请填写起止时间。';
  if (seconds !== '' && (!Number.isInteger(seconds) || seconds < 4 || seconds > 120)) return '成片时长须为 4–120 整秒。';
  return '';
});
const usePhotoPortrait = computed(() => useKling.value || useMuse.value || isHappyWan.value);
const productPeopleSupported = computed(() => capability.value?.productPeopleSupported === true);
const productPeopleMode = computed(() => productPeopleSupported.value && portraitMode.value !== 'replace'
  ? (isHappyWan.value && portraitMode.value === 'none' ? 'none' : 'auto') : undefined);
const portraitTermsRequired = computed(() => productPeopleMode.value !== 'none');
const portraitTermsLabel = computed(() => {
  if (productPeopleMode.value === 'auto') return '如使用商品图中的模特，我确认其为成年人，且已取得用于 AI 生成视频和广告投放的肖像授权';
  if (usePhotoPortrait.value) return `确认图中人物为成年人，且有权将图片交由${isHappyWan.value ? 'HappyWan' : useMuse.value ? 'Muse' : '可灵'}生成视频，并将成片用于广告投放`;
  return '确认所选人像为成年人，且有权用于生成和广告投放';
});
const sourceMatchingReady = computed(() => capability.value?.ready === true && capability.value.sourceMatchingAvailable === true);
const formatPoints = (value: number) => value.toLocaleString('zh-CN', { maximumFractionDigits: 6 });
const expectedOutput = computed<RemakeVideoSpec | undefined>(() => {
  const media = referenceMetadata.value;
  if (!media || referenceError.value || rangeError.value) return;
  const shortEdge = capability.value?.sourceMatchingHd && Math.min(media.width, media.height) >= 900 ? 1080 : 720;
  const longEdge = shortEdge * 16 / 9;
  const portrait = isHappyWan.value && remake.value.orientation !== 'source'
    ? remake.value.orientation === 'portrait' : media.height > media.width || (isHappyWan.value && media.height === media.width);
  return { width: portrait ? shortEdge : longEdge, height: portrait ? longEdge : shortEdge,
    duration_seconds: isHappyWan.value && remake.value.seconds || Math.min(120, Math.max(4, Math.round(
      isHappyWan.value ? (remake.value.end || media.duration) - Number(remake.value.start) : media.duration))) };
});
const queries = useQueryClient();
const balanceWarning = computed(() => {
  const data = capability.value;
  if (!data?.subscribed || data.availablePoints == null || data.availablePoints > 0) return '';
  return pointsBalanceWarning({ enabled: true, balanceStatus: 'EMPTY', availablePoints: data.availablePoints });
});
const orientationLabel = (spec: RemakeVideoSpec) => spec.height > spec.width ? '竖屏 9:16' : '横屏 16:9';
const resolutionLabel = (spec: RemakeVideoSpec) => `${spec.width} × ${spec.height}`;
const pointsRoute = { path: '/accounts', query: { tab: 'workspace' } };

const panel = ref<'new' | 'history' | 'task'>('new');
const tasks = ref<RemakeTask[]>([]), historyError = ref(''), historyLoading = ref(false);
const historyFilter = ref('all'), historyQuery = ref('');
const task = ref<RemakeTask>(), taskId = ref(''), taskLoading = ref(false), taskError = ref('');
const previewFailed = ref(false), previewVersion = ref(0), coverPreviewOpen = ref(false), busy = ref(false);

let productRequest = 0, taskRequest = 0, capabilityRequest = 0, alive = true;
let poll: ReturnType<typeof setTimeout> | undefined;
const inProgress = new Set<RemakeTask['phase']>(['CREATING', 'PLANNING', 'REVIEW', 'CONFIRMING', 'SENDING', 'GENERATING']);
const labels: Record<RemakeTask['phase'], string> = {
  CREATING: '等待分析', PLANNING: '正在分析视频', REVIEW: '方案已就绪', CONFIRMING: '正在准备生成',
  SENDING: '正在提交生成', GENERATING: '正在生成', SUCCEEDED: '成片已就绪', FAILED: '生成失败', NEEDS_ATTENTION: '生成失败',
};
const failedTask = computed(() => task.value?.phase === 'FAILED' || task.value?.phase === 'NEEDS_ATTENTION');
const phaseLabel = (phase: RemakeTask['phase']) => labels[phase] ?? phase;
const formatDate = (date: string) => new Date(date).toLocaleString('zh-CN', { hour12: false, timeZone: 'Asia/Shanghai' });
function message(cause: unknown) {
  const text = cause instanceof Error ? cause.message : '操作未完成，请稍后重试。';
  const reason = (cause as { reason?: unknown } | null)?.reason;
  if (/muse|useapi|\b429\b/i.test(`${text} ${typeof reason === 'string' ? reason : ''}`)) return '生成失败';
  return typeof reason === 'string' && reason ? `${text}（原因码：${reason}）` : text;
}

function taskTone(phase: RemakeTask['phase']) {
  if (phase === 'SUCCEEDED') return 'success';
  if (phase === 'FAILED' || phase === 'NEEDS_ATTENTION') return 'danger';
  return 'progress';
}
function taskAction(phase: RemakeTask['phase']) {
  if (phase === 'SUCCEEDED') return '查看成片';
  return '查看任务';
}
const filteredTasks = computed(() => {
  const query = historyQuery.value.trim().toLowerCase();
  return tasks.value.filter(item => {
    const group = inProgress.has(item.phase) ? 'running' : item.phase === 'SUCCEEDED' ? 'completed'
      : 'failed';
    return (historyFilter.value === 'all' || historyFilter.value === group)
      && (!query || item.product.toLowerCase().includes(query) || item.id.toLowerCase().includes(query));
  });
});
const progressStages = ['正在分析素材', '正在准备生成', '正在生成成片'];
const progressStage = computed(() => {
  const phase = task.value?.phase;
  if (phase === 'CREATING' || phase === 'PLANNING') return 1;
  if (phase === 'REVIEW' || phase === 'CONFIRMING') return 2;
  if (phase === 'SENDING' || phase === 'GENERATING') return 3;
  return 0;
});
const retryReasons: Record<string, string> = {
  product_mismatch: '商品与参考图不一致', fake_brand: '伪造或替换品牌', garbled_text: '乱码或伪文字',
};
const retryStatuses: Record<string, string> = {
  passed: '重试后通过', failed: '重试后仍未通过',
};
const retryReasonLabel = (reason: string) => retryReasons[reason] || '视频一致性检查未通过';
const retryStatusLabel = (status: string) => retryStatuses[status] || '重试中';
// Only older jobs that were deliberately paused before rendering need a start action.
const legacyPreviewQuote = computed(() => task.value?.phase === 'REVIEW' && (task.value.outputSpec?.remake_driven || task.value.outputSpec?.template_driven)
  ? task.value.quote : undefined);
const taskProgress = computed(() => {
  if (!task.value) return '';
  if (legacyPreviewQuote.value) return phaseLabel('REVIEW');
  const stage = task.value.stage ?? '';
  const segment = /^segment_(\d+)_of_(\d+)$/.exec(stage);
  if (segment) return '已完成 ' + segment[1] + ' / ' + segment[2] + ' 段';
  const labels: Record<string, string> = { reading_source: '正在读取原片', source_ready: '正在改编',
    receipt_pending: '原提交结果待确认，未重复提交', submitting_video: '正在提交视频',
    received_video: '正在生成视频', composing: '正在合成',
    waiting_network: task.value.phase === 'GENERATING' ? '正在生成视频' : '正在更新进度' };
  return labels[stage] ?? progressStages[progressStage.value - 1] ?? phaseLabel(task.value.phase);
});

async function loadCapability() {
  const revision = ++capabilityRequest;
  capabilityLoading.value = true;
  capabilityError.value = '';
  try {
    const value = await getRemakeCapability();
    if (alive && revision === capabilityRequest) {
      if (value.availablePoints !== capability.value?.availablePoints) {
        void queries.invalidateQueries({ queryKey: ['account-header-balance'] });
      }
      capability.value = value;
    }
  } catch (cause) {
    if (alive && revision === capabilityRequest) {
      capability.value = undefined;
      capabilityError.value = message(cause);
    }
  } finally {
    if (alive && revision === capabilityRequest) capabilityLoading.value = false;
  }
}
async function loadAccounts() {
  await advertising.load();
  if (!alive || selectedAccount.value) return;
  bindingId.value = activeAccounts.value.find(account => account.accountId === accountId.value)?.accountId
    ?? activeAccounts.value[0]?.accountId ?? '';
}
async function loadProducts(page: number, query = productQuery) {
  if (!bindingId.value || !awemeId.value || busy.value) return;
  const revision = ++productRequest;
  productsLoading.value = true;
  productsError.value = '';
  productPageError.value = '';
  try {
    const pageSize = 6;
    const result = await creationProducts(bindingId.value, awemeId.value, {
      page, pageSize, keyword: query, tab: 'ALL', unpromoted: false,
    });
    if (revision !== productRequest || !alive) return;
    const totalPages = Math.max(result.items.length ? 1 : 0, result.totalPages ?? Math.ceil(result.total / pageSize));
    if (totalPages > 0 && page > totalPages) {
      await loadProducts(totalPages, query);
      return;
    }
    products.value = result.items;
    productPage.value = totalPages > 0 ? page : 1;
    productTotalPages.value = totalPages;
    productPageInput.value = '';
    productQuery = query;
    const returnedSelection = result.items.find(item => item.qcProductId === selectedProduct.value?.qcProductId);
    if (returnedSelection) selectedProduct.value = returnedSelection;
  } catch (cause) {
    if (revision === productRequest && alive) productsError.value = message(cause);
  } finally {
    if (revision === productRequest && alive) productsLoading.value = false;
  }
}
function jumpToProductPage() {
  const input = productPageInput.value.trim();
  if (!input || busy.value || productsLoading.value) return;
  const page = Number(input);
  if (!/^\d+$/.test(input) || page < 1 || page > productTotalPages.value) {
    productPageError.value = `请输入 1 至 ${productTotalPages.value} 的整数页码。`;
    return;
  }
  if (page === productPage.value) {
    productPageInput.value = '';
    return;
  }
  void loadProducts(page);
}
function searchProducts() { void loadProducts(1, keyword.value.trim()); }
watch(bindingId, () => {
  awemeId.value = awemes.value.find(aweme => aweme.isPrimary)?.awemeId ?? awemes.value[0]?.awemeId ?? '';
  for (const item of [reference.value, portraitImage.value]) {
    if (!item) continue;
    item.requestId = crypto.randomUUID();
    item.uploadId = undefined;
    item.assetId = undefined;
    item.nextChunk = 0;
  }
  referenceLinkAssetId.value = '';
  if (referenceSource.value === 'link') referenceMetadata.value = undefined;
});
watch([bindingId, awemeId], () => {
  ++productRequest;
  keyword.value = '';
  productQuery = '';
  products.value = [];
  selectedProduct.value = undefined;
  productPage.value = 1;
  productTotalPages.value = 0;
  productPageInput.value = '';
  productPageError.value = '';
  productsLoading.value = false;
  productsError.value = '';
  furthestStep.value = Math.min(furthestStep.value, 1);
  void loadProducts(1);
});
watch([productPeopleMode, usePhotoPortrait, portraitId, () => selectedProduct.value?.qcProductId], () => {
  portraitTerms.value = false;
});
watch(referenceMetadata, () => {
  if (setupIssue.value?.field === 'reference') setupIssue.value = undefined;
});
watch([reference, portraitImage, productPeopleMode, bindingId, awemeId, () => selectedProduct.value?.qcProductId,
  portraitId, portraitName, rights, portraitTerms, referenceLinkUrl, referenceSource], () => {
  requestId = crypto.randomUUID();
  setupIssue.value = undefined;
  setupError.value = '';
});
function uploadSession(file?: File): RemakeUpload | undefined {
  return file ? { file, requestId: crypto.randomUUID(), nextChunk: 0 } : undefined;
}
function selectReference(file?: File) {
  if (reference.value) rights.value = false;
  referenceSource.value = 'upload';
  referenceLinkUrl.value = '';
  referenceLinkAssetId.value = '';
  reference.value = uploadSession(file);
  referenceMetadata.value = undefined;
  furthestStep.value = 0;
}
function switchReferenceSource(next: 'upload' | 'link') {
  if (busy.value || next === referenceSource.value) return;
  referenceSource.value = next;
  setupIssue.value = undefined;
  setupError.value = '';
  if (next === 'link') {
    reference.value = undefined;
    referenceMetadata.value = undefined;
  } else {
    referenceLinkUrl.value = '';
    referenceLinkAssetId.value = '';
    referenceMetadata.value = undefined;
  }
  furthestStep.value = 0;
}
function promptReferenceRights() {
  setupIssue.value = { field: 'rights', message: '请先阅读并勾选《素材授权与责任协议》，再选择视频。' };
  referenceRights.value?.focus();
}
function selectPortrait(file?: File) {
  portraitImage.value = uploadSession(file);
  portraitTerms.value = false;
}
const fieldError = (field: string) => setupIssue.value?.field === field ? setupIssue.value.message : '';
function validateStep(step: number) {
  const portraitMissing = usePhotoPortrait.value ? !portraitImage.value
    : !/^asset-[A-Za-z0-9_-]{4,120}$/.test(portraitId.value.replace(/^asset:\/\//, '')) || !portraitName.value;
  const issues: { when: boolean; field: string; message: string }[][] = [
    [
      { when: !rights.value, field: 'rights', message: '请阅读并同意协议，确认参考视频的使用授权。' },
      { when: referenceSource.value === 'upload' && !reference.value, field: 'reference', message: '请上传参考视频。' },
      { when: referenceSource.value === 'upload' && useMuse.value && (reference.value?.file.size ?? 0) > 50 * 1024 * 1024,
        field: 'reference', message: 'Muse 参考视频最多50MB，请压缩完整视频后上传。' },
      { when: referenceSource.value === 'link' && !referenceLinkUrl.value.trim(), field: 'reference', message: '请粘贴抖音视频链接。' },
      { when: referenceSource.value === 'link' && !!linkFormatError.value, field: 'reference', message: linkFormatError.value },
      { when: !!referenceError.value, field: 'reference', message: referenceError.value },
      { when: referenceSource.value === 'upload' && !!reference.value && referenceMetadata.value === undefined, field: 'reference', message: '正在读取视频规格，请稍候。' },
    ],
    [
      { when: !bindingId.value || !awemeId.value, field: 'account', message: '请选择千川账户和抖音账号。' },
      { when: !selectedProduct.value, field: 'product', message: '请选择目标商品。' },
      { when: !!selectedProduct.value && !selectedProduct.value.imageUrls?.length && !selectedProduct.value.imageUrl,
        field: 'product', message: '所选商品没有可用的商品图，请重新选择。' },
    ],
    [
      { when: !!rangeError.value, field: 'options', message: rangeError.value },
      { when: !productPeopleMode.value && portraitMissing,
        field: 'portrait', message: usePhotoPortrait.value ? '请上传已授权的成年人像图。' : '请填写有效的方舟人像 ID 和名称。' },
      { when: portraitTermsRequired.value && !portraitTerms.value, field: 'portraitTerms', message: '请确认人物素材的使用授权。' },
    ],
  ];
  setupIssue.value = issues[step]?.find(issue => issue.when);
  return !setupIssue.value;
}
function goToStep(next: number) {
  if (busy.value) return;
  if (next > setupStep.value) {
    for (let step = 0; step < next; step++) {
      if (!validateStep(step)) { setupStep.value = step; return; }
    }
  }
  setupIssue.value = undefined;
  setupError.value = '';
  setupStep.value = next;
  furthestStep.value = Math.max(furthestStep.value, next);
}
async function importReferenceLink() {
  if (referenceLinkAssetId.value) return referenceLinkAssetId.value;
  const extractedLinkUrl = extractedReferenceLinkUrl.value;
  if (!extractedLinkUrl || !rights.value) throw new Error(invalidShareLink);
  const linkId = importId;
  const binding = bindingId.value;
  const useEngine = isHappyWan.value;
  if (!useEngine) uploadProgress.value = { label: '正在下载链接视频', percent: 50 };
  for (let attempt = 0; attempt < 90; attempt++) {
    if (linkId !== importId || !rights.value) throw new Error('参考视频已更换');
    const result = await importRemakeLink(binding, linkId, extractedLinkUrl, useEngine, true);
    if (linkId !== importId || !rights.value) throw new Error('参考视频已更换');
    if (result.status === 'downloading') {
      await new Promise(resolve => window.setTimeout(resolve, 2500));
      continue;
    }
    if (result.status === 'failed' || !result.assetId) {
      importId = crypto.randomUUID();
      throw new Error('未取得公开视频，请更换链接或改用本地上传。');
    }
    referenceMetadata.value = { duration: result.durationSeconds, width: result.width, height: result.height };
    if (referenceError.value) throw new Error(referenceError.value);
    referenceLinkAssetId.value = result.assetId;
    linkPreview.value = result.preview;
    return result.assetId;
  }
  throw new Error('视频仍在下载，请稍后查询原导入。');
}

async function previewLink() {
  if (!validateStep(0) || !bindingId.value || linkBusy.value) return;
  const revision = linkRevision;
  linkBusy.value = true;
  try { await importReferenceLink(); }
  catch (cause) {
    if (revision === linkRevision) setupIssue.value = { field: 'reference', message: message(cause) };
  } finally {
    if (revision === linkRevision) {
      linkBusy.value = false;
      if (setupIssue.value?.field === 'options') setupIssue.value = undefined;
    }
  }
}
async function continueSetup() {
  if (busy.value || !sourceMatchingReady.value) return;
  if (setupStep.value < 2) { goToStep(setupStep.value + 1); return; }
  for (let step = 0; step < setupSteps.value.length; step++) {
    if (!validateStep(step)) { setupStep.value = step; return; }
  }
  if (linkBusy.value) {
    setupIssue.value = { field: 'options', message: '视频仍在下载，完成后即可提交。' };
    return;
  }
  const product = selectedProduct.value, video = reference.value, kling = usePhotoPortrait.value, peopleMode = productPeopleMode.value;
  if (!product) return;
  const portraitTermsConfirmed = portraitTermsRequired.value && portraitTerms.value;
  busy.value = true;
  setupError.value = '';
  const upload = (session: RemakeUpload, kind: 'video' | 'image', label: string) => {
    uploadProgress.value = { label, percent: 0 };
    return uploadRemakeMedia(session, kind, bindingId.value, percent => {
      uploadProgress.value = { label: percent === 100 ? '正在校验' + label.replace(/^上传/, '') : label, percent };
    });
  };
  try {
    let referenceId: string;
    if (referenceSource.value === 'link') {
      try {
        referenceId = await importReferenceLink();
      } catch (cause) {
        setupIssue.value = { field: 'reference', message: message(cause) };
        setupStep.value = 0;
        return;
      }
      if (rangeError.value) {
        setupIssue.value = { field: 'options', message: rangeError.value };
        return;
      }
    } else {
      if (!video) return;
      referenceId = await upload(video, 'video', '上传参考视频');
    }
    const portraitImageId = !peopleMode && kling && portraitImage.value ? await upload(portraitImage.value, 'image', '上传人物图') : undefined;
    uploadProgress.value = undefined;
    const result = await createRemake({ requestId, bindingId: bindingId.value, awemeId: awemeId.value,
      productId: product.qcProductId, referenceId,
      portraitId: peopleMode || kling ? undefined : portraitId.value,
      portraitName: peopleMode || kling ? undefined : portraitName.value, portraitImageId,
      productPeopleMode: peopleMode, rightsConfirmed: rights.value,
      portraitTermsConfirmed, followSource: true,
      remake: isHappyWan.value ? { ...remake.value, preview: false, start: remake.value.start || 0,
        end: remake.value.end || undefined, seconds: remake.value.seconds || undefined } : undefined });
    requestId = crypto.randomUUID();
    portraitMode.value = 'auto';
    portraitTerms.value = false;
    setupStep.value = 0;
    await openTask(result.id, result);
  } catch (cause) { setupError.value = message(cause); }
  finally { busy.value = false; uploadProgress.value = undefined; }
}

function changePanel(next: typeof panel.value) {
  ++taskRequest;
  clearTimeout(poll);
  panel.value = next;
  coverPreviewOpen.value = false;
  taskError.value = '';
  taskLoading.value = false;
  historyLoading.value = false;
}
async function newTask() {
  if (panel.value === 'new') return;
  changePanel('new');
  await loadCapability();
}
async function history() {
  changePanel('history');
  const revision = taskRequest;
  historyLoading.value = true;
  historyError.value = '';
  try {
    const value = await listRemakes();
    if (alive && revision === taskRequest) tasks.value = value;
  } catch {
    if (alive && revision === taskRequest) historyError.value = '任务记录暂时无法加载，请稍后重试。';
  } finally {
    if (alive && revision === taskRequest) historyLoading.value = false;
  }
}
function show(result: RemakeTask) {
  const previous = task.value;
  task.value = result;
  if (previous?.phase !== result.phase && ['CONFIRMING', 'GENERATING', 'SUCCEEDED', 'FAILED'].includes(result.phase)) {
    void loadCapability();
  }
}
async function fetchTask(id: string, revision: number, keepPolling: boolean) {
  let again = keepPolling;
  try {
    const result = await getRemake(id);
    if (!alive || revision !== taskRequest) return;
    taskError.value = '';
    show(result);
    again = inProgress.has(result.phase);
  } catch {
    if (alive && revision === taskRequest && !keepPolling) taskError.value = '暂未获取任务进度，请稍后刷新。';
  } finally {
    if (alive && revision === taskRequest) taskLoading.value = false;
  }
  if (again && alive && revision === taskRequest) poll = setTimeout(() => void fetchTask(id, revision, true), 5000);
}
async function openTask(id: string, summary?: RemakeTask) {
  changePanel('task');
  taskId.value = id;
  task.value = undefined;
  previewFailed.value = false;
  if (summary) show(summary);
  await refreshTask();
}
async function refreshTask() {
  if (!taskId.value || taskLoading.value) return;
  clearTimeout(poll);
  const revision = ++taskRequest;
  taskLoading.value = true;
  previewFailed.value = false;
  await fetchTask(taskId.value, revision, !!task.value && inProgress.has(task.value.phase));
  if (alive && revision === taskRequest && !taskError.value) previewVersion.value++;
}
const referenceRepairAvailable = (stage?: string) => stage === 'reference_repair_available' || stage === 'muse_reference_repair_available';
const resumableStage = (stage?: string) => stage === 'review_refreshed' || stage === 'muse_review_refreshed' || referenceRepairAvailable(stage);
async function startLegacyPreview() {
  const id = task.value?.id, quote = legacyPreviewQuote.value;
  if (!id || !quote || busy.value) return;
  busy.value = true;
  clearTimeout(poll);
  const revision = ++taskRequest;
  taskError.value = '';
  try {
    const result = await confirmTemplateRemake(id, quote.points);
    if (alive && revision === taskRequest) await openTask(id, result);
  } catch (cause) {
    if (alive && revision === taskRequest) taskError.value = message(cause);
  } finally { busy.value = false; }
}
async function resumeCheckpoint() {
  if (!task.value || busy.value || !resumableStage(task.value.stage)) return;
  const id = task.value.id;
  const revision = taskRequest;
  busy.value = true;
  taskError.value = '';
  try {
    const quote = await getRemakeResumeQuote(id);
    if (!alive || revision !== taskRequest) return;
    const repair = quote.referenceRepair ? '先重新导入报错的参考图，只补交失败的分镜。' : '';
    await ElMessageBox.confirm(`${repair}保留已审核的 ${quote.retainedSeconds} 秒，只生成剩余 ${quote.remainingSeconds} 秒。预计 ${formatPoints(quote.points)} 积分，成片交付后按实际用量结算。`,
      '从审核断点继续', { confirmButtonText: '确认续跑', cancelButtonText: '取消', type: 'info' });
    if (!alive || revision !== taskRequest) return;
    const result = await resumeRemake(id, quote);
    if (alive && revision === taskRequest) await openTask(id, result);
  } catch (cause) {
    if (alive && revision === taskRequest && cause !== 'cancel' && cause !== 'close') taskError.value = message(cause);
  } finally { busy.value = false; }
}
async function save() {
  if (!task.value || task.value.assetId || busy.value) return;
  const current = task.value;
  busy.value = true;
  taskError.value = '';
  try {
    const { assetId } = await saveRemake(current.id);
    if (task.value?.id === current.id) task.value.assetId = assetId;
    emit('saved');
  } catch (cause) { taskError.value = message(cause); }
  finally { busy.value = false; }
}
onMounted(() => { void loadCapability(); void loadAccounts(); });
onUnmounted(() => { ++linkRevision; importId = crypto.randomUUID(); alive = false; clearTimeout(poll); });
</script>

<style src="./video-remake.css"></style>
