<template>
  <el-dialog :model-value="true" title="爆款复刻" width="min(1080px, calc(100vw - 32px))" append-to-body
    class="remake-dialog" align-center :close-on-click-modal="false" :close-on-press-escape="!busy && !rightsAgreementOpen && !coverPreviewOpen && !photoPreview" :show-close="!busy"
    @close="emit('close')">
    <template #header="{ titleId, titleClass }">
      <div class="remake-heading">
        <span :id="titleId" :class="titleClass">爆款复刻</span>
        <span v-if="panel === 'new'">借鉴参考视频的方法，为你的商品制作新视频。</span>
      </div>
    </template>
    <div class="remake-workspace" :class="{ 'remake-wizard': panel === 'new' }">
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
          {{ capability.availablePoints < 0 ? '欠' : '可用积分' }} {{ formatPoints(Math.abs(capability.availablePoints)) }}
        </router-link>
      </div>

      <div v-if="panel === 'new'" class="remake-grid" :key="screenKey">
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

          <div v-else-if="accountsLoading" class="remake-empty" role="status">正在加载广告账户…</div>
          <section v-else-if="!bindingId || !awemeId" class="remake-access">
            <template v-if="accountsError">
              <p role="alert">{{ accountsError }}</p>
              <el-button @click="advertising.load">重新加载</el-button>
            </template>
            <template v-else-if="!accountId && accounts.length">
              <p>请先在页面顶部选择一个广告账户，再新建复刻。</p>
              <el-button @click="emit('close')">返回素材中心</el-button>
            </template>
            <template v-else>
              <p>{{ bindingId ? '当前千川账户暂无可用抖音号。' : '请先绑定或重新授权千川账户。' }}</p>
              <router-link class="remake-link" to="/accounts?tab=oauth" @click="emit('close')">管理广告账户与授权</router-link>
            </template>
          </section>

          <form v-else class="remake-form" @submit.prevent>
            <ol class="remake-steps" aria-label="准备素材的步骤">
              <li v-for="(item, index) in setupSteps" :key="item" :class="{ current: setupStep === index }">
                <button type="button" :aria-current="setupStep === index ? 'step' : undefined"
                  :disabled="busy || index > furthestStep" @click="goToStep(index)">
                  <span>{{ index + 1 }}</span>{{ item }}
                </button>
              </li>
            </ol>

            <div v-if="setupStep === 0" class="remake-step-body">
              <div>
                <h3>选择参考视频</h3>
                <p class="remake-muted">{{ referenceSource === 'library' ? '从当前可用的素材库中选择 1 条视频作为参考。' : '学习开场、节奏和展示方法，画面与文案会为你的商品重新制作。' }}</p>
              </div>
              <div class="remake-source-switch" role="group" aria-label="参考视频来源">
                <button type="button" :aria-pressed="referenceSource === 'upload'" :disabled="busy" @click="switchReferenceSource('upload')">本地上传</button>
                <button type="button" :aria-pressed="referenceSource === 'library'" :disabled="busy" @click="switchReferenceSource('library')">从素材库选择</button>
                <button type="button" :aria-pressed="referenceSource === 'link'" :disabled="busy" @click="switchReferenceSource('link')">粘贴链接</button>
              </div>
              <template v-if="referenceSource === 'upload'">
                <RemakeFilePicker kind="video" label="点击选择或拖入参考视频" :file="reference?.file" :disabled="busy"
                  :allow-trim="isHappyWan" :max-video-mb="useMuse ? 50 : 200"
                  :approval-required="!rights" @blocked="promptReferenceRights" @change="selectReference"
                  @metadata="referenceMetadata = $event" />
                <p v-if="reference && referenceMetadata === undefined" class="remake-muted" role="status">正在检查视频规格…</p>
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
              <RemakeLibraryPicker v-else-if="referenceSource === 'library'" :selected="libraryVideo" :disabled="busy" @pick="chooseLibrary" />
              <div v-else class="remake-link-import">
                <label>抖音视频链接
                  <span class="remake-search"><AssetIcon name="link" />
                  <input v-model.trim="referenceLinkUrl" type="text" inputmode="url" :disabled="busy"
                    placeholder="粘贴视频链接或整段分享文案" @paste="handleReferenceLinkPaste">
                  </span>
                </label>
                <select v-if="linkChoices.length > 1" v-model="referenceLinkUrl" :disabled="busy" aria-label="选择参考视频">
                  <option disabled value="">请选择一条作品</option>
                  <option v-for="url in linkChoices" :key="url" :value="url">{{ url }}</option>
                </select>
                <p v-if="extractedReferenceLinkUrl && !referenceError && !fieldError('reference')" class="remake-success">
                  {{ referenceLinkAssetId ? '已获取参考视频' : '链接格式正确，下一步检查是否可用' }}
                </p>
                <p v-if="!linkPreview" class="remake-muted">打开抖音公开视频，点击「分享」→「复制链接」。粘贴整段分享文案时，系统会自动提取链接。</p>
                <template v-if="isHappyWan">
                  <el-button v-if="!linkPreview" :loading="linkBusy" :disabled="!rights || !bindingId || !extractedReferenceLinkUrl || busy" @click="previewLink">
                    {{ linkBusy ? '正在获取视频' : '获取并预览' }}
                  </el-button>
                  <video v-else class="remake-link-preview" :src="linkPreview" controls controlslist="nodownload" @contextmenu.prevent playsinline preload="metadata"></video>
                </template>
              </div>
              <p v-if="stepIssue(0)?.field === 'reference' && libraryVideo && !referenceError" role="alert" class="remake-error">{{ stepIssue(0)?.message }}</p>
              <p v-if="referenceError || fieldError('reference') || (referenceSource === 'link' && linkFormatError)" class="remake-error" role="alert">
                {{ referenceError || fieldError('reference') || linkFormatError }}
                <template v-if="referenceSource === 'link'">也可改用本地上传或从素材库选择。</template>
              </p>
              <div class="remake-rights-row">
                <label class="remake-check"><input ref="referenceRights" v-model="rights" type="checkbox" :disabled="busy"
                  :aria-describedby="fieldError('rights') ? 'remake-video-rights-error' : undefined">我已阅读并同意协议，确认有权编辑参考视频和商品图并用于商业广告</label>
                <button type="button" class="remake-agreement-link" aria-haspopup="dialog" :disabled="busy"
                  @click="rightsAgreementOpen = true">《素材授权与责任协议》</button>
              </div>
              <p v-if="fieldError('rights')" id="remake-video-rights-error" class="remake-error" role="alert">{{ fieldError('rights') }}</p>
            </div>

            <div v-else-if="choosingProduct" class="remake-step-body remake-pick-product">
              <h3>选择商品</h3>
              <div class="remake-catalog">
                <div class="remake-search"><AssetIcon name="search" />
                  <input v-model="keyword" type="search" aria-label="搜索目标商品" placeholder="搜索商品名称 / ID" :disabled="busy"
                    @keydown.enter.prevent="searchProducts">
                  <el-button :loading="productsLoading" :disabled="busy" @click="searchProducts">搜索</el-button>
                </div>
                <p v-if="productsError" class="remake-error" role="alert">{{ productsError }}</p>
                <div v-if="products.length" class="remake-products" :aria-busy="productsLoading">
                  <button v-for="product in products" :key="product.qcProductId" type="button" class="remake-product"
                    :aria-pressed="selectedProduct?.qcProductId === product.qcProductId"
                    :disabled="busy || productsLoading" @click="selectedProduct = product">
                    <span class="remake-product-image"><img v-if="product.imageUrl" :src="product.imageUrl" alt="" loading="lazy"><AssetIcon v-else name="image" /></span>
                    <span class="remake-product-meta"><strong :title="product.name">{{ product.name }}</strong><small>商品 ID：{{ product.qcProductId }}</small><small v-if="product.category">{{ product.category }}</small></span>
                    <span class="remake-radio"></span>
                  </button>
                </div>
                <p v-else-if="productsLoading" class="remake-muted" role="status">正在加载商品…</p>
                <p v-else-if="!productsError" class="remake-muted" role="status">没有符合条件的商品。</p>
                <p v-if="fieldError('product')" class="remake-error" role="alert">{{ fieldError('product') }}</p>
                <nav v-if="productTotalPages > 0" class="remake-pager" aria-label="商品分页">
                  <span>共 {{ productTotal }} 件</span>
                  <div class="remake-pager-pages">
                    <el-button link class="remake-pager-arrow remake-pager-prev" aria-label="上一页"
                      :disabled="busy || productPage <= 1 || productsLoading" @click="loadProducts(productPage - 1)">
                      <AssetIcon name="chevron-right" />
                    </el-button>
                    <button v-for="page in visiblePages" :key="page" type="button" :aria-current="page === productPage ? 'page' : undefined"
                      :disabled="busy || productsLoading" @click="loadProducts(page)">{{ page }}</button>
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

            <div v-else-if="setupStep === 1 && selectedProduct" class="remake-step-body">
              <h3>选择目标商品</h3>
              <div class="remake-picked">
                <img v-if="selectedProduct.imageUrl" :src="selectedProduct.imageUrl" alt="">
                <span class="remake-product-meta"><strong :title="selectedProduct.name">{{ selectedProduct.name }}</strong>
                  <small>商品 ID：{{ selectedProduct.qcProductId }}</small></span>
                <el-button type="primary" plain :disabled="busy" @click="configuring = false">更换商品</el-button>
              </div>
              <div class="remake-gallery-title"><strong>商品参考图</strong>
                <small>请使用已获授权的同款图片，仅用于本次复刻。</small>
                <el-button v-if="edited" type="primary" link :disabled="busy" @click="resetPhotos">恢复原图</el-button>
              </div>
              <div class="remake-photos">
                <div v-for="(photo, index) in photos" :key="photo.src" class="remake-photo">
                  <button type="button" :aria-label="'预览商品图 ' + (index+1)" @click="photoPreview = photo.src">
                    <img :src="photo.src" alt=""><AssetIcon name="search" />
                  </button>
                  <button type="button" :aria-label="'移除商品图 ' + (index+1)" :disabled="busy" @click="removePhoto(index)"><AssetIcon name="close" /></button>
                </div>
                <input ref="extraInput" hidden type="file" multiple accept=".jpg,.jpeg,.png,.webp" :disabled="busy" @change="supplement">
                <el-button plain type="primary" :disabled="busy || photos.length >= photoLimit" @click="extraInput?.click()"><AssetIcon name="plus" />补充图片</el-button>
              </div>
              <p v-if="photoError || fieldError('gallery')" role="alert" class="remake-error">{{ photoError || fieldError('gallery') }}</p>
              <div class="remake-gallery-title"><strong>展示重点</strong>
                <span v-for="tag in highlights" :key="tag">{{ tag }}</span>
              </div>
              <strong>出镜方式</strong>
              <label class="remake-display"><input type="checkbox" checked disabled>商品展示 <small>默认开启，镜头呈现由系统判断</small></label>
              <div v-if="isHappyWan && productPeopleSupported" class="remake-person-options">
                <label class="remake-person-option"><input v-model="portraitMode" type="radio" value="auto" :disabled="busy">自动选角</label>
                <label v-if="cardModelSupported" class="remake-person-option"><input v-model="portraitMode" type="radio" value="card"
                  :disabled="busy">{{ cardFallbackSupported ? '优先使用商品卡模特' : '使用商品卡模特' }}</label>
                <label v-if="sourcePeopleSupported" class="remake-person-option"><input v-model="portraitMode" type="radio" value="source"
                  :disabled="busy">保留原片模特</label>
                <label class="remake-person-option"><input v-model="portraitMode" type="radio" value="replace"
                  :disabled="busy || remake.mode === 'montage'">使用指定人物出镜</label>
                <label class="remake-person-option"><input v-model="portraitMode" type="radio" value="none" :disabled="busy">不出镜</label>
                <p class="remake-person-hint" aria-live="polite">{{ preserveSourcePeople
                  ? '仅替换商品，尽量保留原片模特的外貌、服装、动作和表情。请提供不露脸的同款商品图。将使用原片换品，画幅和时长跟随选段；不适合时停止生成，不自动换人。'
                  : useCardModel ? cardCastingHint
                  : remake.mode === 'montage' ? '商品图卡点不支持指定演员。'
                  : useCustomPortrait ? '上传已获授权的成年人像，作为独立角色参考。商品图卡点不支持自选人像。'
                  : portraitMode === 'none' ? '只展示商品与环境，不安排人物出镜。'
                  : remake.mode === 'edit' ? '直接换品不自动替换演员。如需更换演员，请选「跟随原片」或「只学拍法」。'
                  : '需要人物出镜时，优先从形象库匹配适合商品和使用场景的成年模特，不沿用原片人物身份。' }}</p>
              </div>
              <div v-else-if="productPeopleSupported" class="remake-person-options">
                <label class="remake-person-option">
                  <input v-model="useCustomPortrait" type="checkbox" :disabled="busy">
                  <span>使用指定人物出镜</span>
                </label>
                <p class="remake-person-hint">不上传时优先使用商品图中的模特。没有模特时，按参考视频中的角色生成表演者。</p>
              </div>
              <template v-if="useCardModel">
                <div v-if="cardPhotos.length" class="remake-card-models" role="radiogroup" aria-label="选择商品卡模特图片">
                  <label v-for="(photo, index) in cardPhotos" :key="photo.src">
                    <img :src="photo.src" alt="">
                    <input v-model="cardModelUrl" type="radio" name="card-model" :value="photo.src" :disabled="busy"
                      :aria-label="'商品卡模特图 ' + (index + 1)">
                  </label>
                </div>
                <p v-else class="remake-error" role="alert">没有可选的商品卡图，请恢复商品图或改用「使用指定人物出镜」。</p>
                <p v-if="fieldError('cardModel')" class="remake-error" role="alert">{{ fieldError('cardModel') }}</p>
                <label v-if="capability?.alternateCardSupported && cardPhotos.length > 1" class="remake-check">
                  <input v-model="alternateCard" type="checkbox" :disabled="busy">
                  首选图不可用时，允许从本次其他已授权商品卡图中选择同款模特
                </label>
                <label v-if="cardFallbackSupported && cardPhotos.length" class="remake-check">
                  <input v-model="generateIfEmpty" type="checkbox" :disabled="busy">
                  {{ allowAlternateCard ? '找不到合适模特且有同款无人图时，自动生成 AI 新模特' : '所选图无人时，自动生成 AI 新模特' }}
                </label>
              </template>
              <template v-if="!productPeopleMode && !preserveSourcePeople && !useCardModel">
                <RemakeFilePicker v-if="usePhotoPortrait" kind="image" label="上传指定人物图片" :file="portraitImage?.file"
                  :disabled="busy" :uploaded="!!portraitImage?.assetId" @change="selectPortrait">
                  <small v-if="portraitImage && !portraitImage.assetId">{{ uploadProgress?.label.includes('人物图') ? '人物图片上传中…' : '确认授权并点击下一步后上传' }}</small>
                </RemakeFilePicker>
                <template v-else>
                  <div class="remake-row">
                    <label>方舟预置虚拟人像 ID<input v-model.trim="portraitId" placeholder="asset-…" maxlength="136" :disabled="busy"></label>
                    <label>人物名称<input v-model.trim="portraitName" placeholder="输入人像名称" maxlength="80" :disabled="busy"></label>
                  </div>
                  <a class="remake-link" href="https://ark.volcengine.com/region:cn-beijing/docs/avatar-library"
                    target="_blank" rel="noopener noreferrer">查看方舟虚拟人像库 <AssetIcon name="chevron-right" /></a>
                </template>
                <p v-if="!usePhotoPortrait && portraitId && portraitName && stepIssue(1)?.field === 'portrait'" class="remake-error" role="alert">{{ stepIssue(1)?.message }}</p>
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

            <div v-else class="remake-step-body remake-confirm">
              <section v-if="isHappyWan" class="remake-settings" aria-label="复刻设置">
                <h3>复刻方式与声音</h3>
                <div class="remake-direction">
                  <div class="remake-choice">
                    <label>复刻方式
                      <select v-model="remake.mode" :disabled="busy || preserveSourcePeople" aria-describedby="remake-mode-effect">
                        <option v-for="(option, key) in modes" :key="key" :value="key"
                          :disabled="(key === 'montage' && useCustomPortrait) || (useCardModel && (key === 'edit' || key === 'montage'))">{{ option.label }}</option>
                      </select>
                    </label>
                    <p id="remake-mode-effect" class="remake-muted" aria-live="polite">{{ preserveSourcePeople
                      ? '为保留原片模特，已锁定原片换品、画幅和时长。仍可选片段和声音，配乐与音色需另行授权。'
                      : selectedMode.effect }}</p>
                    <label v-if="remake.mode === 'edit' && !preserveSourcePeople" class="remake-check">
                      <input v-model="adaptEdit" type="checkbox" :disabled="busy">
                      无法直接换品时，改用跟随原片，不沿用原片人物身份
                    </label>
                  </div>
                  <div class="remake-choice">
                    <label>声音
                      <select v-model="remake.audio" :disabled="busy" aria-describedby="remake-audio-effect">
                        <option v-for="(option, key) in sounds" :key="key" :value="key"
                          :disabled="key === 'native' && remake.mode === 'montage'">{{ option.label }}</option>
                      </select>
                    </label>
                    <p id="remake-audio-effect" class="remake-muted" aria-live="polite">{{ sounds[remake.audio].effect }}</p>
                  </div>
                  <div class="remake-wide source-sound" role="group" aria-label="原片声音授权">
                    <div class="remake-sound-title"><AssetIcon name="audio" />原片声音<span role="status">{{ soundPlan }}</span></div>
                    <label><input type="checkbox" :checked="sourceSound.reuseMusic" :disabled="busy || !canReuseSound"
                      @change="remake.reuseMusic = ($event.target as HTMLInputElement).checked">
                      <span><strong>保留原配乐</strong>需获得剪辑及广告商用授权</span></label>
                    <label><input type="checkbox" :checked="sourceSound.reuseSinging" :disabled="busy || !sourceSound.reuseMusic"
                      @change="remake.reuseSinging = ($event.target as HTMLInputElement).checked">
                      <span><strong>保留歌曲演唱</strong>{{ sourceSound.reuseMusic ? '需获得原唱录音剪辑及广告商用授权' : '需先勾选「保留原配乐」' }}</span></label>
                    <label><input type="checkbox" :checked="sourceSound.reuseVoice" :disabled="busy || !canReuseSound"
                      @change="remake.reuseVoice = ($event.target as HTMLInputElement).checked">
                      <span><strong>沿用原片音色</strong>需本人授权用于声音复刻及广告投放</span></label>
                    <p class="remake-muted">{{ soundHint }}</p>
                  </div>
                  <label class="remake-wide">补充要求（可选）
                    <input v-model.trim="remake.instruction" maxlength="1000" :disabled="busy" placeholder="例如：保留开头的误会，最后再揭晓">
                  </label>
                </div>
                <div class="remake-settings-title"><h3>选段、画幅和时长</h3>
                  <small v-if="referenceMetadata">原片 {{ referenceMetadata.duration.toFixed(1) }} 秒，选段需为 4–120 秒</small>
                </div>
                <div class="remake-direction remake-output">
                  <label>原片起点（秒）<input v-model.number="remake.start" type="number" min="0" :max="referenceMetadata?.duration" step="0.1" :disabled="busy" placeholder="0"></label>
                  <label>原片终点（秒）<input v-model.number="remake.end" type="number" min="4" :max="referenceMetadata?.duration" step="0.1" :disabled="busy" placeholder="到结尾"></label>
                  <label>成片画幅<select v-model="remake.orientation" :disabled="busy || preserveSourcePeople">
                    <option value="source">跟随原片</option><option value="portrait">竖屏 9:16</option><option value="landscape">横屏 16:9</option>
                  </select></label>
                  <label>成片时长（秒）<input v-model.number="remake.seconds" type="number" min="4" max="120" :disabled="busy || preserveSourcePeople" placeholder="跟随选段"></label>
                  <p v-if="rangeError || fieldError('options')" class="remake-error remake-wide" role="alert">{{ rangeError || fieldError('options') }}</p>
                </div>
              </section>
              <h3>本次如何制作？</h3>
              <ul class="remake-outline">
                <li>{{ method }}</li>
                <li v-if="remake.mode === 'montage'">按节奏切换所选商品图，展示{{ highlights.join('、') }}。</li>
                <li v-else-if="preserveSourcePeople">只换商品，尽量保留原片模特的外貌、服装、动作和表情，无人镜头不新增人物。</li>
                <li v-else>围绕{{ highlights.join('、') }}，用所选商品参考图重新制作画面与文案。</li>
                <li>{{ appearance }}，{{ soundPlan }}。</li>
              </ul>
              <h3>保留与调整</h3>
              <div class="remake-row">
                <div class="remake-adjust"><AssetIcon name="video" /><strong>借鉴</strong><small>{{ selectedMode.borrow }}</small></div>
                <div class="remake-adjust"><AssetIcon name="note" /><strong>重做</strong><small>{{ isHappyWan ? selectedMode.redo : '商品画面、具体文案与场景' }}</small></div>
              </div>
              <h3>本次使用</h3>
              <div class="remake-row">
                <div class="remake-use"><img v-if="photos[0]" :src="photos[0].src" alt="">
                  <span class="remake-product-meta"><strong :title="selectedProduct?.name">{{ selectedProduct?.name }}</strong>
                    <small>{{ photos.length }} 张商品参考图</small></span></div>
                <div class="remake-use"><img v-if="portraitPreview" :src="portraitPreview" alt=""><AssetIcon v-else name="user" />
                  <strong>{{ appearance }}</strong></div>
              </div>
              <div class="remake-quote"><AssetIcon name="mountain" /><strong>成片规格</strong><span>{{ specLabel }}</span></div>
              <div class="remake-quote"><AssetIcon name="tag" /><strong>费用</strong><div><b>{{ feeLabel }}</b>
                <p class="remake-muted">分析后自动生成。</p></div></div>
            </div>
          </form>
        </div>

        <aside class="remake-side-card remake-summary" aria-label="本次生成">
          <h3>本次生成</h3>
          <dl>
            <div v-for="row in summaryRows" :key="row.label" :class="{ populated: hasReference }">
              <span class="remake-file-icon"><AssetIcon :name="row.icon" /></span>
              <dt>{{ row.label }}</dt>
              <dd :title="row.value">{{ row.value }}</dd>
              <img v-if="row.image" :key="row.image" :src="row.image" alt="" @error="hideUnavailableImage">
            </div>
          </dl>
          <p v-if="balanceWarning" class="remake-error" role="status">{{ balanceWarning }}</p>
        </aside>
        <el-dialog :model-value="!!photoPreview" title="商品参考图" append-to-body align-center
          width="min(700px, 92vw)" @close="photoPreview = ''">
          <img class="remake-cover-full" :src="photoPreview" alt="商品参考图">
        </el-dialog>
      </div>

      <footer v-if="panel === 'new' && sourceMatchingReady && !capabilityLoading && !accountsLoading && bindingId && awemeId" class="remake-actions">
        <div v-if="uploadProgress" class="remake-upload-progress" role="status">
          <span>{{ uploadProgress.label }}</span>
          <el-progress v-if="uploadProgress.percent >= 0" :percentage="uploadProgress.percent" :aria-label="uploadProgress.label" />
        </div>
        <div v-else-if="setupError" class="remake-error" role="alert">{{ setupError }}</div>
        <div v-else class="remake-hint" role="status">
          <AssetIcon :name="canContinue ? 'check-circle' : 'info-line'" /><span :title="hint">{{ hint }}</span>
        </div>
        <el-button v-if="canCancel" @click="cancelUpload">取消上传</el-button>
        <template v-else>
          <el-button :disabled="busy || setupStep === 0" @click="back">上一步</el-button>
          <el-button type="primary" class="remake-submit" :loading="busy || linkBusy"
            :disabled="!canContinue" @click="continueSetup">{{ actionLabel }}</el-button>
        </template>
      </footer>

      <section v-if="panel === 'history'" class="remake-history">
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
            <span class="remake-status" :data-tone="taskTone(item.phase)">{{ phaseLabel(item.phase, item.stage) }}</span>
            <el-button link type="primary" @click="openTask(item.id, item)">{{ taskAction(item.phase) }} <AssetIcon name="chevron-right" /></el-button>
          </li>
        </ul>
      </section>

      <section v-else-if="panel === 'task'" class="remake-task" :class="{ 'remake-task--with-gallery': progressStage && task?.productImageUrls?.length }">
        <div class="remake-task-header">
          <el-button link :disabled="busy" @click="history"><AssetIcon name="arrow-left" />返回任务列表</el-button>
          <span v-if="task" class="remake-muted">任务 ID {{ task.id }}</span>
        </div>
        <div v-if="taskLoading && !task" class="remake-empty" role="status">正在加载任务详情…</div>
        <template v-if="task">
          <div class="remake-task-title"><h3>{{ task.product }}</h3>
            <span class="remake-status" :data-tone="taskTone(task.phase)" role="status">{{ phaseLabel(task.phase, task.stage) }}</span>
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
              <p v-if="task.plan?.platform_overlay" class="remake-muted">
                {{ task.plan.platform_overlay.method === 'matched' ? '已匹配同源无水印画面' :
                  task.plan.platform_overlay.method === 'local' ? '已处理参考片角标' : '已核对参考片' }}<template
                  v-if="task.plan.platform_overlay.trimmed_seconds">，已去除 {{ task.plan.platform_overlay.trimmed_seconds }} 秒独立片尾</template>。
              </p>
              <p v-if="task.plan?.card_model" class="remake-muted">出镜设置：使用商品卡模特 · 不沿用原片人物身份</p>
              <p v-if="task.plan?.follow_scene" class="remake-muted">已使用完整选段作视频参考，跟随原片场景、运镜和动作。</p>
              <p v-if="task.plan?.scene_change === 'idea'" class="remake-muted">经确认，已按原片节奏用商品图重创，未使用原片画面和声音。</p>
              <p v-if="task.plan?.platform_overlay?.reshoot?.length" class="remake-muted">已单独重拍角标遮挡的镜头，其余镜头继续参考原片。</p>
              <p v-if="task.plan?.generated_actor" class="remake-muted">已使用同款无人商品图，已按设置使用 AI 新模特。</p>
              <p v-if="task.plan?.image_reshoot" class="remake-muted">已按原片节奏用商品图{{ task.plan.restage_reason ? '创意重拍' : '重拍' }}，未使用原片画面。</p>
              <p v-if="task.plan?.adapted" class="remake-muted">{{ task.plan.mode === 'idea'
                ? '原画面不适合直接使用，已按原片节奏用商品图重新创作。'
                : '原片不适合直接换品，已参考原片拍法重新制作。' }}</p>
              <div v-if="task.plan?.sound_summary" class="remake-sound-result">
                <p v-if="task.requestedSound"><span>提交设置</span>{{ describeSound(task.requestedSound) }}</p>
                <p><span>成片声音</span>{{ deliveredSoundLabel(task.plan.sound_summary) }}</p>
              </div>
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
              <p v-if="sceneChange" class="remake-muted" role="status">{{ sceneChange }} 确认前不会生成视频或扣积分。</p>
              <p v-if="needsAdjustment(task.phase, task.stage) && task.stage" class="remake-muted">
                {{ adjustmentMessage(task) }}{{ task.stage.startsWith('output_') ? '未交付成片，未扣积分。' : '未发起视频生成，未扣积分。' }}
              </p>
              <div v-if="task.plan?.script" class="remake-plan">
                <p v-if="task.plan.hook">{{ task.plan.hook }}</p>
                <p v-if="task.plan.product_action">{{ task.plan.product_action }}</p>
                <details><summary>展开分镜</summary>{{ task.plan.script }}</details>
              </div>
              <p v-if="task.quote" class="remake-muted">预计 {{ formatPoints(task.quote.points) }} 积分。</p>
              <p v-if="task.stage === 'receipt_pending'" class="remake-muted">请勿重复创建。若状态长时间未更新，请将上方任务 ID 提供给客服核对。</p>
              <p v-else-if="task.stage?.startsWith('recovering_')" class="remake-muted">已保留完成的片段，正在查询原任务，无需重新提交。可关闭弹窗，稍后查看进度。</p>
              <p v-else-if="progressStage && !legacyPreviewQuote" class="remake-muted">可关闭弹窗，稍后从任务记录查看进度。</p>
              <p v-if="taskError" class="remake-error" role="alert">{{ taskError }}</p>
              <div class="remake-progress-actions">
                <el-button v-if="sceneChange" :disabled="busy || taskLoading" @click="adjustSource">暂不重拍，调整设置</el-button>
                <el-button v-if="legacyPreviewQuote" type="primary" :loading="busy" :disabled="taskLoading" @click="startLegacyPreview">{{ sceneChange ? '同意重拍并生成' : '开始生成' }}</el-button>
                <el-button v-if="inProgress.has(task.phase)" :loading="taskLoading" :disabled="busy" @click="refreshTask">刷新状态</el-button>
                <el-button v-else-if="resumableStage(task.stage)" type="primary" :loading="busy" @click="resumeCheckpoint">
                  {{ referenceRepairAvailable(task.stage) ? '修复参考图并继续' : '从审核断点继续' }}
                </el-button>
                <el-button v-else-if="needsAdjustment(task.phase, task.stage)" type="primary" :disabled="busy"
                  @click="adjustSource">{{ lastDraft?.id === task.id ? '调整复刻设置' : '重新选择素材' }}</el-button>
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
  createRemake, confirmTemplateRemake, getRemake, getRemakeCapability, getRemakeEstimate, getRemakeResumeQuote, resumeRemake, importRemakeLink, listRemakes, saveRemake, uploadRemakeMedia,
  type RemakeCapability, type RemakeInput, type RemakeTask, type RemakeSound, type RemakeUpload, type RemakeVideoSpec,
} from '@/features/creative/videoRemakeApi';
import AssetIcon from './AssetIcon.vue';
import RemakeFilePicker from './RemakeFilePicker.vue';
import { importRemakeLibrary } from '@/features/creative/videoRemakeApi';
import type { LibraryItemVo } from '@/features/creative/creativeApi';
import { assetUrl } from './assetFormat';
import RemakeLibraryPicker from './RemakeLibraryPicker.vue';
import { useRemakeGallery } from './useRemakeGallery';
import { requestInboxRefresh } from '@/features/tenant/inboxRefresh';

const props = defineProps<{ initialTask?: string }>();
const emit = defineEmits<{ close: []; saved: [] }>();
const advertising = useAdvertisingAccountsStore();
const { accounts, accountId, selectedAccount, selectedAwemeId: awemeId,
  loading: accountsLoading, error: accountsError } = storeToRefs(advertising);
void advertising.load();
const bindingId = computed(() => !accountsLoading.value && !accountsError.value && selectedAccount.value?.status === 'ACTIVE'
  ? selectedAccount.value.accountId : '');
const products = ref<CreationProduct[]>([]), selectedProduct = ref<CreationProduct>();
const keyword = ref(''), productPage = ref(1), productTotalPages = ref(0), productsLoading = ref(false), productsError = ref('');
const productPageInput = ref(''), productPageError = ref('');
let productQuery = '';

const reference = ref<RemakeUpload>(), portraitImage = ref<RemakeUpload>();
type ReferenceSource = 'upload' | 'link' | 'library';
const referenceSource = ref<ReferenceSource>('upload');
const libraryVideo = ref<LibraryItemVo>();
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
const portraitMode = ref<'auto' | 'card' | 'source' | 'replace' | 'none'>('auto');
const cardModelUrl = ref('');
const generateIfEmpty = ref(true);
const alternateCard = ref(false);
const adaptEdit = ref(false);
const lastDraft = ref<{ id: string; portrait: typeof portraitMode.value; cardUrl: string; generateIfEmpty: boolean }>();
const useCustomPortrait = computed({
  get: () => portraitMode.value === 'replace',
  set: (value: boolean) => { portraitMode.value = value ? 'replace' : 'auto'; },
});
const rights = ref(false), portraitTerms = ref(false);
const rightsAgreementOpen = ref(false);
const setupSteps = computed(() => ['选择参考视频', '选择目标商品', isHappyWan.value ? '设置与确认' : '确认生成']);
const configuring = ref(false);
const choosingProduct = computed(() => setupStep.value === 1 && !configuring.value);
const screenKey = computed(() => choosingProduct.value ? 'picker' : setupStep.value);
const setupStep = ref(0), furthestStep = ref(0);
const setupIssue = ref<{ field: string; message: string }>();
const setupError = ref('');
const uploadProgress = ref<{ label: string; percent: number }>();
let requestId = crypto.randomUUID();

const capability = ref<RemakeCapability>(), capabilityLoading = ref(true), capabilityError = ref('');
const useKling = computed(() => capability.value?.kling4Available === true);
const useMuse = computed(() => capability.value?.museAvailable === true);
const isHappyWan = computed(() => capability.value?.modelProfile === 'happywan_remake_v1');
const defaultSound = { reuseMusic: true, reuseVoice: true, reuseSinging: true };
const remake = ref({ mode: 'auto', audio: 'auto', orientation: 'source', instruction: '', ...defaultSound,
  start: '' as number | '', end: '' as number | '', seconds: '' as number | '' });
const followsSource = computed(() => !['idea', 'montage'].includes(remake.value.mode));
const canReuseSound = computed(() => rights.value && followsSource.value && remake.value.audio !== 'silent');
// Keep user choices when temporarily muted, but only display and submit applicable options.
const sourceSound = computed(() => ({
  audio: remake.value.audio,
  reuseMusic: canReuseSound.value && remake.value.reuseMusic,
  reuseSinging: canReuseSound.value && remake.value.reuseMusic && remake.value.reuseSinging,
  reuseVoice: canReuseSound.value && remake.value.reuseVoice,
}));
const linkPreview = ref<string>();
const linkBusy = ref(false);
let importId = crypto.randomUUID(), linkRevision = 0;
watch([referenceLinkUrl, referenceSource, reference, libraryVideo, bindingId], () => {
  importId = crypto.randomUUID();
  ++linkRevision;
  linkPreview.value = undefined;
  linkBusy.value = false;
  referenceLinkAssetId.value = '';
  if (referenceSource.value === 'link') referenceMetadata.value = undefined;
  remake.value.start = remake.value.end = '';
  Object.assign(remake.value, defaultSound);
}, { flush: 'sync' });
watch(remake, () => {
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
const sourcePeopleSupported = computed(() => isHappyWan.value && productPeopleSupported.value && capability.value?.sourcePeopleSupported === true);
const preserveSourcePeople = computed(() => portraitMode.value === 'source');
const cardModelSupported = computed(() => isHappyWan.value && productPeopleSupported.value && capability.value?.cardModelSupported === true);
const useCardModel = computed(() => portraitMode.value === 'card');
const cardFallbackSupported = computed(() => cardModelSupported.value && capability.value?.cardFallbackSupported === true);
const allowGeneratedActor = computed(() => useCardModel.value && cardFallbackSupported.value && generateIfEmpty.value);
const allowAlternateCard = computed(() => useCardModel.value && capability.value?.alternateCardSupported === true
  && cardPhotos.value.length > 1 && alternateCard.value);
const cardCastingHint = computed(() => allowAlternateCard.value
  ? '优先使用首选图，必要时从已授权的同款商品卡图中另选一位成年模特。' + (allowGeneratedActor.value ? '无合适人选时可用同款无人图生成新模特。' : '')
  : allowGeneratedActor.value
  ? '优先用所选图中的已授权成年模特，确认图中无人时由 AI 生成新模特。原片无人时补拍展示镜头，不沿用原片人脸。'
  : '只用所选图中已授权的成年模特。请选择单人、正脸清晰的同款商品图。原片无人时补拍展示镜头，不沿用原片人脸。');
const productPeopleMode = computed(() => productPeopleSupported.value && portraitMode.value !== 'replace' && portraitMode.value !== 'source'
  ? (isHappyWan.value && (portraitMode.value === 'none' || portraitMode.value === 'card') ? portraitMode.value : 'auto') : undefined);
const portraitTermsRequired = computed(() => productPeopleMode.value !== 'none');
const portraitTermsLabel = computed(() => {
  if (allowAlternateCard.value) return '确认本次选中的所有商品卡图中模特均为成年人，均已授权本次 AI 视频生成及商业广告投放';
  if (useCardModel.value) return '如所选图有模特，确认其为成年人，已取得本人同意将肖像用于本次 AI 视频生成及商业广告投放';
  if (preserveSourcePeople.value) return '确认原片出镜模特均为成年人，已取得本人同意，将其肖像用于本次 AI 编辑、生成及商业广告投放';
  if (productPeopleMode.value === 'auto') return '如使用商品图中的模特，我确认其为成年人，且已取得用于 AI 生成视频和广告投放的肖像授权';
  if (usePhotoPortrait.value) return `确认图中人物为成年人，且有权将图片交由${isHappyWan.value ? 'HappyWan' : useMuse.value ? 'Muse' : '可灵'}生成视频，并将成片用于广告投放`;
  return '确认所选人像为成年人，且有权用于生成和广告投放';
});
const sourceMatchingReady = computed(() => capability.value?.ready === true && capability.value.sourceMatchingAvailable === true);
const formatPoints = (value: number) => value.toLocaleString('zh-CN', { maximumFractionDigits: 6 });
const expectedOutput = computed<RemakeVideoSpec | undefined>(() => {
  const media = referenceMetadata.value;
  if (!media || referenceError.value || rangeError.value) return;
  const shortEdge = !isHappyWan.value && !useMuse.value && capability.value?.sourceMatchingHd && Math.min(media.width, media.height) >= 900 ? 1080 : 720;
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

const photoLimit = computed(() => isHappyWan.value ? 48 : 6);
const { photos, photoError, edited, resetPhotos, removePhoto, supplement } = useRemakeGallery(selectedProduct, photoLimit);
const cardPhotos = computed(() => photos.value.filter(photo => !photo.upload));
const selectedCard = computed(() => cardPhotos.value.find(photo => photo.src === cardModelUrl.value));
const extraInput = ref<HTMLInputElement>(), photoPreview = ref(''), portraitPreview = ref('');
const productTotal = ref(0);
const visiblePages = computed(() => {
  const count = Math.min(productTotalPages.value, 4);
  const first = Math.max(1, Math.min(productPage.value - 1, productTotalPages.value - count + 1));
  return Array.from({ length: count }, (_, i) => first + i);
});
watch([portraitImage, productPeopleMode, preserveSourcePeople, selectedCard], ([image, mode, preserve, card], _, cleanup) => {
  if (mode === 'card') {
    portraitPreview.value = card?.src ?? '';
    return;
  }
  portraitPreview.value = !mode && !preserve && image ? URL.createObjectURL(image.file) : '';
  const src = portraitPreview.value;
  if (src) cleanup(() => URL.revokeObjectURL(src));
});
const highlights = computed(() => {
  const product = selectedProduct.value;
  const tags = product?.tags?.filter(tag => tag && !/^[A-Z_]+$/.test(tag)) ?? [];
  return tags.length ? tags.slice(0, 3) : [product?.category?.split('>').pop() || '商品外观', '使用细节'];
});
const specLabel = computed(() => {
  const spec = expectedOutput.value;
  if (!spec) return rangeError.value ? '请调整选段或时长' : hasReference.value ? '跟随原片，分析后确定' : '选择参考后确认';
  return '1 条 · ' + spec.duration_seconds + ' 秒 · ' + orientationLabel(spec).slice(3) + ' · ' + resolutionLabel(spec);
});
const estimate = ref<string>();
const estimating = ref(false);
watch(() => {
  const spec = expectedOutput.value;
  if (!capability.value?.ready || !spec) return;
  return { seconds: spec.duration_seconds, resolution: Math.min(spec.width, spec.height),
    mode: remake.value.mode, audio: remake.value.audio };
}, (params, _, cleanup) => {
  estimate.value = undefined;
  estimating.value = !!params;
  if (!params) return;
  const request = new AbortController();
  const timer = window.setTimeout(async () => {
    try {
      const { points } = await getRemakeEstimate(params, request.signal);
      if (!request.signal.aborted && points != null && Number.isFinite(points)) estimate.value = formatPoints(points);
    } catch {
      // A preview is optional; never reuse an estimate for a different configuration.
    } finally {
      if (!request.signal.aborted) estimating.value = false;
    }
  }, 300);
  cleanup(() => { window.clearTimeout(timer); request.abort(); });
});
const feeLabel = computed(() => estimate.value ? '预估 ' + estimate.value + ' 积分' :
  !hasReference.value ? '选择参考后估算' : estimating.value ? '正在估算…' : '以任务报价为准');
const hasReference = computed(() => !!(reference.value || libraryVideo.value || extractedReferenceLinkUrl.value));
const appearance = computed(() => {
  if (isHappyWan.value && remake.value.mode === 'montage') return '商品图展示（不额外生成演员）';
  if (preserveSourcePeople.value) return '保留原片模特';
  if (useCardModel.value) return !selectedCard.value ? '商品卡模特（待选择）'
    : allowAlternateCard.value ? '商品卡模特（可换同款图' + (allowGeneratedActor.value ? '或生成 AI 新模特）' : '）')
    : allowGeneratedActor.value ? '商品卡模特优先（无人则用 AI 新模特）' : '仅使用商品卡模特';
  if (productPeopleMode.value === 'none') return '仅商品展示（不出镜）';
  if (productPeopleMode.value === 'auto') return isHappyWan.value ? '商品展示（自动选角）' : '商品展示（默认）';
  if (!usePhotoPortrait.value) return portraitName.value || '预置人像（待选择）';
  return '商品展示＋指定人物' + (portraitImage.value ? '' : '（待上传）');
});
function hideUnavailableImage(event: Event) {
  (event.target as HTMLImageElement).hidden = true;
}
const summaryRows = computed(() => {
  const seconds = referenceMetadata.value?.duration;
  const name = libraryVideo.value?.filename || reference.value?.file.name || (extractedReferenceLinkUrl.value ? '抖音视频链接' : '待选择');
  return [
    { label: '参考视频', icon: 'video', value: name + (seconds ? ' · ' + Math.round(seconds) + ' 秒' : ''),
      image: libraryVideo.value?.posterUrl && assetUrl(libraryVideo.value.posterUrl) },
    { label: '目标商品', icon: 'tag', value: selectedProduct.value?.name || '待选择', image: photos.value[0]?.src },
    { label: '出镜方式', icon: 'user', value: appearance.value, image: portraitPreview.value },
    ...(isHappyWan.value && setupStep.value === 2 ? [{ label: '声音与配乐', icon: 'audio', value: soundPlan.value }] : []),
    { label: '成片规格', icon: 'mountain', value: specLabel.value },
    { label: '费用', icon: 'sparkle', value: feeLabel.value },
  ];
});
interface RemakeOption { label: string; effect: string }
const modes: Record<string, RemakeOption & { borrow: string; redo: string }> = {
  auto: {
    label: '跟随原片', borrow: '场景、构图、运镜、动作与节奏', redo: '商品、选定的人物与文案',
    effect: '用完整选段作参考，尽量保留原场景、运镜和动作。若需改用商品图重拍，会先请你确认。',
  },
  edit: {
    label: '原片换品', borrow: '原片构图、动作与节奏', redo: '商品外观与相关口播',
    effect: '尽量保留原场景和动作。不能直接换品时，会先评估创意重拍，等你确认后再生成。',
  },
  reference: {
    label: '只学拍法', borrow: '镜头顺序、运镜与节奏', redo: '商品画面与具体文案',
    effect: '按原片的镜头顺序、运镜和节奏重新拍你的商品，不直接修改原画面。',
  },
  idea: {
    label: '只借创意', borrow: '悬念、反差或情绪', redo: '场景、剧情、动作与结尾',
    effect: '只借鉴原片吸引人的悬念或反差，围绕你的商品重新设计故事和镜头。',
  },
  montage: {
    label: '商品图卡点', borrow: '原片节奏与重音', redo: '商品图的展示顺序与切换节奏',
    effect: '用选中的商品图跟着节奏切换，不额外生成人物或动作。适合快速展示款式和细节。',
  },
};
const selectedMode = computed(() => modes[remake.value.mode]);
const sounds = computed<Record<string, RemakeOption>>(() => ({
  auto: followsSource.value
    ? { label: '自动（参考节奏）', effect: '有口播时根据你的商品重写台词，人物说话时按新配音同步口型。' }
    : { label: '自动（按剧情）', effect: remake.value.mode === 'montage'
      ? '根据商品图切换的节奏安排声音，通常以配乐为主。'
      : '根据新剧情和人物表现安排对白、旁白、配乐或静音。' },
  native: { label: '现场声（音画同步）', effect: '人物口播按新台词和配音同步口型，无法对齐时优先切换为商品特写。' },
  narration: { label: '独立旁白', effect: '单独生成画外音讲解商品，画面中的人物无需开口。适合介绍卖点和用法。' },
  silent: { label: '静音', effect: '成片只保留画面，不含人声、环境音和配乐。适合后期自行配音。' },
}));
const method = computed(() => '参考' + (referenceSource.value === 'link' ? '抖音视频' : '所选视频') + '的' + selectedMode.value.borrow + '。');
function deliveredSoundLabel(summary: string) {
  return summary.replace(/^新同期声/, '新生成的现场声').replace(/^同期声·已参考原音色/, '现场声 · 已参考原音色');
}
function describeSound(choice: RemakeSound) {
  if (choice.audio === 'silent') return '静音';
  const music = choice.reuseMusic ? (choice.reuseSinging ? '优先保留原配乐及演唱' : '优先保留原配乐') : '按需选用曲库配乐';
  const mode = choice.audio === 'auto' ? '自动' : sounds.value[choice.audio]?.label;
  return [mode, music, choice.reuseVoice && '优先原片音色'].filter(Boolean).join(' · ');
}
const soundPlan = computed(() => isHappyWan.value ? describeSound(sourceSound.value) : '按画面节奏重新配音');
const soundHint = computed(() => {
  if (remake.value.audio === 'silent') return '如需使用原片声音，请先切换到非静音模式。';
  if (!followsSource.value) return selectedMode.value.label + '不支持原片声音。可切换到跟随原片、原片换品或只学拍法。';
  if (sourceSound.value.reuseMusic) return '点击「确认生成」表示已取得所选声音的授权。若无法提取原配乐，可能改用曲库配乐。';
  if (sourceSound.value.reuseVoice) return '点击「确认生成」表示已取得原片音色授权。未勾选原配乐时，将按需选用曲库配乐。';
  return '跟随原片节奏不会自动保留背景音乐。需要沿用时，请勾选「保留原配乐」。';
});
const actionLabel = computed(() => {
  if (canContinue.value && setupIssue.value && ['gallery', 'portrait', 'reference'].includes(setupIssue.value.field)) return '重试';
  if (choosingProduct.value) return '使用该商品';
  if (setupStep.value !== 2) return '下一步';
  return estimate.value ? '确认生成 · 约 ' + estimate.value + ' 积分' : '确认生成';
});
const hint = computed(() => {
  if (setupStep.value === 0) {
    if (!hasReference.value) return { upload: '请上传参考视频', library: '请选择参考视频', link: '请粘贴抖音视频链接' }[referenceSource.value];
    if (!rights.value) return '请确认素材使用授权';
    if (setupIssue.value?.field === 'reference') return '请检查参考视频或更换来源';
    if (referenceSource.value === 'link') return linkBusy.value ? '正在获取视频' : referenceLinkAssetId.value ? '参考视频已就绪' : '下一步检查链接是否可用';
    if (reference.value && referenceMetadata.value === undefined) return '正在检查视频规格';
    return '已选择 1 条参考视频';
  }
  if (choosingProduct.value) return selectedProduct.value ? '已选择：' + selectedProduct.value.name : '请选择 1 件商品';
  if (setupStep.value === 1) {
    if (!photos.value.length) return '请补充商品参考图';
    if (useCardModel.value && !selectedCard.value) return '请选择一张同款商品卡图片';
    if (preserveSourcePeople.value) {
      if (!sourcePeopleSupported.value) return '当前服务不支持保留原片模特，请重新选择出镜方式';
      return portraitTerms.value ? '已选择：保留原片模特' : '请确认原片成年模特的肖像授权';
    }
    if (!productPeopleMode.value && usePhotoPortrait.value && !portraitImage.value) return '请上传人物图片并确认授权';
    if (!productPeopleMode.value && !usePhotoPortrait.value && (!portraitId.value || !portraitName.value)) return '请填写人像 ID 和名称';
    if (portraitTermsRequired.value && !portraitTerms.value) return '请确认人物素材的使用授权';
    return '已选择：' + selectedProduct.value?.name;
  }
  return rangeError.value ? '请检查成片设置' : isHappyWan.value ? selectedMode.value.label + ' · ' + soundPlan.value : '提交后可在任务记录中查看进度';
});

const panel = ref<'new' | 'history' | 'task'>('new');
const tasks = ref<RemakeTask[]>([]), historyError = ref(''), historyLoading = ref(false);
const historyFilter = ref('all'), historyQuery = ref('');
const task = ref<RemakeTask>(), taskId = ref(''), taskLoading = ref(false), taskError = ref('');
const previewFailed = ref(false), previewVersion = ref(0), coverPreviewOpen = ref(false), busy = ref(false);

let productRequest = 0, taskRequest = 0, capabilityRequest = 0, alive = true;
let poll: ReturnType<typeof setTimeout> | undefined;
const inProgress = new Set<RemakeTask['phase']>(['CREATING', 'PLANNING', 'REVIEW', 'CONFIRMING', 'SENDING', 'GENERATING']);
const labels: Record<RemakeTask['phase'], string> = {
  CREATING: '等待分析', PLANNING: '正在分析视频', REVIEW: '方案待确认', CONFIRMING: '正在准备生成',
  SENDING: '正在提交生成', GENERATING: '正在生成', SUCCEEDED: '成片已就绪', FAILED: '生成失败', NEEDS_ATTENTION: '生成失败',
};
const failedTask = computed(() => task.value?.phase === 'FAILED' || task.value?.phase === 'NEEDS_ATTENTION');
const needsAdjustment = (phase: RemakeTask['phase'], stage?: string) =>
  phase === 'FAILED' && !!stage && Object.hasOwn(sourceIssue, stage);
const phaseLabel = (phase: RemakeTask['phase'], stage?: string) =>
  stage === 'receipt_pending' && inProgress.has(phase) ? '回执待核对' : labels[phase] ?? phase;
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
  if (phase === 'REVIEW') return '查看方案';
  if (phase === 'SUCCEEDED') return '查看成片';
  return '查看任务';
}
const filteredTasks = computed(() => {
  const query = historyQuery.value.trim().toLowerCase();
  return tasks.value.filter(item => {
    const group = inProgress.has(item.phase) ? 'running' : item.phase === 'SUCCEEDED' ? 'completed' : 'failed';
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
const sceneChange = computed(() => {
  const change = task.value?.phase === 'REVIEW' && task.value.plan?.scene_change;
  if (!change) return '';
  if (change === 'partial') return '部分镜头无法保留原场景。是否仅用商品图重拍这些镜头，其余镜头继续参考原片？';
  if (change === 'idea') return '无法沿用原场景。是否改用商品图重新创作？不会使用原片画面和声音。';
  const reason = task.value?.plan?.restage_reason;
  if (reason) {
    const why = {
      effects: '原片特效与主体融在一起，无法直接替换商品。',
      composition: '原片构图不适合直接换品。',
      motion: '原片动作不适合展示这件商品。',
      cast: '直接换品会保留原片人脸，与你的出镜设置不符。',
      format: '当前画幅、时长或出镜设置不适合直接换品。',
    };
    if (Object.hasOwn(why, reason)) {
      const keep = reason === 'effects' ? '尽量还原特效和节奏' : '尽量保留运镜和节奏';
      return why[reason] + '是否用商品图创意重拍？会' + keep + '，不会使用原片画面。';
    }
  }
  return '无法保留原场景。是否仅按原片节奏用商品图重拍？重拍不会使用原片画面。';
});
const legacyPreviewQuote = computed(() => task.value?.phase === 'REVIEW' && (task.value.outputSpec?.remake_driven || task.value.outputSpec?.template_driven)
  ? task.value.quote : undefined);
const sourceIssue: Record<string, string> = {
  source_face: '原片人物不适合当前复刻方式，请检查选段有无受限或无关人脸，或改用可重拍的片段。',
  source_face_uncertain: '复核后仍无法确认人物画面是否适合当前出镜方式。请换用清晰、没有无关人脸的选段。',
  source_card_image: '所选商品卡模特图无法读取，请刷新商品或重新选图。',
  source_card_model: '无法确认所选商品卡模特，请选择正脸清晰、仅有一位成年模特的同款商品图。',
  source_logo: '存在无法排除的第三方标识，请调整选段或更换参考视频。',
  source_brand_position: '无法稳定跟踪第三方标识，或打码可能遮挡主体。请选择标识较少的片段。',
  output_brand_unconfirmed: '成片未通过标识检查。请调整选段或换用背景更干净的参考视频。',
  output_safety_unconfirmed: '未能确认成片内容符合要求，请核对素材后重试。',
  source_watermark: '请调整选段或更换已获授权的无水印原片。',
  source_overlay_uncertain: '无法安全处理平台标识或复检未通过。请调整选段或使用已获授权的无水印原片。',
  source_overlay_short: '去除独立片尾后不足 4 秒，请延长正文选段。',
  source_interference: '原片中的特效、构图或遮挡让系统无法单独替换商品。请改选能清楚看到实物的片段，或选择「只借创意」。',
  source_motion: '原片动作不适合直接展示这件商品，请换个选段，或选择「只学拍法」。',
  source_visual_uncertain: '复核后仍无法确认原片中的主体和动作。请截取商品连续、清晰出镜的一段。',
  source_safety: '未通过内容或授权检查，请更换合规且已获授权的素材。',
  source_safety_uncertain: '未能确认素材内容和授权是否符合要求，请检查或更换相关素材。',
  source_gallery: '没有找到符合出镜要求的同款商品图。请补一张同色、无遮挡、不露脸的商品全貌图。',
  source_edit_mismatch: '原片动作、出镜方式或成片规格不适合直接换品。请调整设置，或自行改选「跟随原片」。',
  source_model_incompatible: '无法确认原片模特适合保留。请选择已获授权、成年模特清晰且无其他无关人脸的片段。',
  source_model_product_image: '为避免混用其他模特，请补充一张不含人脸的同款商品图。',
  source_model_ratio: '保留原片模特需要 9:16 竖屏或 16:9 横屏视频，请更换参考视频。',
  source_incompatible: '选段不适合直接复刻。请检查人物、标识和画幅，或更换选段。',
};
function adjustmentMessage(item: RemakeTask) {
  const issue = item.sourceIssue;
  const fallback = sourceIssue[item.stage ?? ''] ?? '';
  const source = !issue || issue.subject === 'source';
  const position = source
    ? item.issueSecond != null ? `原片约第 ${item.issueSecond} 秒：` : issue ? '原片：' : ''
    : issue.subject === 'portrait' ? '指定人物图：'
    : (issue.subject === 'gallery' ? '商品参考图' : '补充图片') + (issue.image ? `第 ${issue.image} 张` : '') + '：';
  if (!issue) return position + fallback;
  const reasons = {
    restricted_face: '人物不符合当前出镜要求', content: '未通过内容检查', rights: '存在授权冲突',
    watermark: '检测到第三方或平台水印', fixed_logo: '存在无法排除的第三方标识', uncertain: '复核后仍无法确认素材是否可用',
  };
  const reason = issue.reason && Object.hasOwn(reasons, issue.reason) ? reasons[issue.reason] : null;
  if (source && (!reason || issue.reason === 'watermark')) return position + fallback;
  const action = source ? '请调整选段或更换已授权的原片。'
    : issue.subject === 'portrait' ? '请更换清晰、已获授权的成年人物图。' : '请更换已获授权的同款商品图。';
  return position + (reason ?? '未能确认图片是否可用') + '，' + action;
}
const taskProgress = computed(() => {
  if (!task.value) return '';
  if (legacyPreviewQuote.value) return phaseLabel('REVIEW');
  const stage = task.value.stage ?? '';
  if (task.value.phase === 'FAILED' && stage === 'source_interference') return '无法直接替换原片中的商品';
  if (task.value.phase === 'FAILED' && needsAdjustment(task.value.phase, stage)) return '未生成可交付的成片';
  const segment = /^segment_(\d+)_of_(\d+)$/.exec(stage);
  if (segment) return '已完成 ' + segment[1] + ' / ' + segment[2] + ' 段';
  const clip = /^(rendering|recovering)_(\d+)_of_(\d+)$/.exec(stage);
  if (clip) return (clip[1] === 'recovering' ? '正在找回' : '正在生成') + '第 ' + clip[2] + ' 段，共 ' + clip[3] + ' 段';
  const labels: Record<string, string> = { reading_source: '正在读取原片', source_ready: '正在改编',
    analyzing_source: '正在检查参考画面', reviewing_source: '正在复核参考画面', source_reviewed: '正在确认复刻方式',
    reviewing_gallery: '正在复核商品参考图', reviewing_portrait: '正在复核指定人物图',
    masking_source: '正在遮挡参考片中的第三方标识', checking_source_mask: '正在复检参考画面',
    locating_overlay: '正在区分平台角标和署名', processing_overlay: '正在处理参考片角标和片尾',
    verifying_overlay: '正在复检参考片主体和标识', overlay_checked: '参考片复检通过',
    source_mask_checked: '正在确认复刻方式', checking_brands: '正在检查成片标识', checking_output_safety: '正在核对成片内容',
    masking_brands: '正在遮挡成片中的第三方标识', checking_brand_mask: '正在复检成片标识',
    receipt_pending: '原提交结果待确认，未重复提交', submitting_video: '正在提交视频',
    received_video: '正在生成视频', composing: '正在合成',
    checking_redraw: '正在检查背景重绘方案', redraw_approved: '正在准备重绘背景',
    checking_final_mask: '正在复检成片标识', repairing_output: '正在修复成片',
    reviewing_output: '正在复核成片画面', saving_segment_frame: '正在准备片段衔接画面',
    restoring_media: '正在恢复已生成的视频', saving_cover: '正在保存成片封面',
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
async function loadProducts(page: number, query = productQuery) {
  if (!bindingId.value || !awemeId.value) return;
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
    productTotal.value = result.total;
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
watch([bindingId, awemeId], (_, [previousBinding]) => {
  if (previousBinding) {
    cancelUpload();
    resetSetup();
  }
  lastDraft.value = undefined;
  ++productRequest;
  keyword.value = '';
  productQuery = '';
  configuring.value = false;
  portraitTerms.value = false;
  productTotal.value = 0;
  products.value = [];
  selectedProduct.value = undefined;
  productPage.value = 1;
  productTotalPages.value = 0;
  productPageInput.value = '';
  productPageError.value = '';
  productsLoading.value = false;
  productsError.value = '';
  setupStep.value = furthestStep.value = 0;
  void loadProducts(1);
}, { immediate: true });
let previousSettings: Pick<typeof remake.value, 'mode' | 'orientation' | 'seconds'> | undefined;
watch(preserveSourcePeople, (preserve) => {
  if (preserve) {
    const { mode, orientation, seconds } = remake.value;
    previousSettings = { mode, orientation, seconds };
    Object.assign(remake.value, { mode: 'edit', orientation: 'source', seconds: '' });
  } else if (previousSettings) {
    if (previousSettings.mode === 'montage' && useCustomPortrait.value) previousSettings.mode = 'auto';
    Object.assign(remake.value, previousSettings);
    previousSettings = undefined;
  }
});
watch(useCardModel, (enabled) => {
  if (!enabled) cardModelUrl.value = '';
  else if (['edit', 'montage'].includes(remake.value.mode)) remake.value.mode = 'auto';
});
watch(() => selectedProduct.value?.qcProductId, () => { cardModelUrl.value = ''; });
watch([photos, cardModelUrl, portraitMode], () => { alternateCard.value = false; });
watch([() => remake.value.mode, portraitMode, reference, libraryVideo, referenceLinkUrl], () => { adaptEdit.value = false; });
watch([portraitMode, productPeopleMode, usePhotoPortrait, portraitId, portraitName, photos, cardModelUrl, () => selectedProduct.value?.qcProductId,
  reference, libraryVideo, referenceLinkUrl, referenceSource, rights, allowGeneratedActor, allowAlternateCard], () => {
  portraitTerms.value = false;
});
watch(referenceMetadata, () => {
  if (setupIssue.value?.field === 'reference') setupIssue.value = undefined;
});
watch([reference, portraitImage, portraitMode, productPeopleMode, bindingId, awemeId, () => selectedProduct.value?.qcProductId,
  portraitId, portraitName, rights, portraitTerms, referenceLinkUrl, referenceSource, photos, libraryVideo, cardModelUrl,
  allowGeneratedActor, allowAlternateCard, adaptEdit], () => {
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
function switchReferenceSource(next: ReferenceSource) {
  if (busy.value || next === referenceSource.value) return;
  referenceSource.value = next;
  setupIssue.value = undefined;
  setupError.value = '';
  reference.value = undefined;
  libraryVideo.value = undefined;
  linkChoices.value = [];
  referenceLinkUrl.value = '';
  referenceMetadata.value = undefined;
  rights.value = false;
  furthestStep.value = 0;
}
function chooseLibrary(item: LibraryItemVo) {
  if (libraryVideo.value?.id === item.id || busy.value) return;
  if (libraryVideo.value) rights.value = false;
  libraryVideo.value = item;
  referenceMetadata.value = item.durationSec && item.width && item.height
    ? { duration: item.durationSec, width: item.width, height: item.height } : undefined;
  furthestStep.value = 0;
}
watch(referenceLinkUrl, (_, old) => {
  if (old) rights.value = false;
  furthestStep.value = 0;
});
watch(() => photos.value.map(photo => photo.src), () => {
  if (!selectedCard.value) cardModelUrl.value = '';
  requestId = crypto.randomUUID();
  portraitTerms.value = false;
  setupError.value = '';
  setupIssue.value = undefined;
});
function promptReferenceRights() {
  setupIssue.value = { field: 'rights', message: '请先阅读并勾选《素材授权与责任协议》，再选择视频。' };
  referenceRights.value?.focus();
}
function selectPortrait(file?: File) {
  portraitImage.value = uploadSession(file);
  portraitTerms.value = false;
}
const fieldError = (field: string) => setupIssue.value?.field === field ? setupIssue.value.message : '';
function stepIssue(step: number) {
  const portraitMissing = usePhotoPortrait.value ? !portraitImage.value
    : !/^asset-[A-Za-z0-9_-]{4,120}$/.test(portraitId.value.replace(/^asset:\/\//, '')) || !portraitName.value;
  const issues: { when: boolean; field: string; message: string }[][] = [
    [
      { when: !rights.value, field: 'rights', message: '请阅读并同意协议，确认参考视频的使用授权。' },
      { when: referenceSource.value === 'upload' && !reference.value, field: 'reference', message: '请上传参考视频。' },
      { when: referenceSource.value === 'library' && !libraryVideo.value, field: 'reference', message: '请选择参考视频。' },
      { when: (libraryVideo.value?.sizeBytes ?? 0) > (useMuse.value ? 50 : 200) * 1024 * 1024,
        field: 'reference', message: '视频超过大小限制，请更换视频。' },
      { when: referenceSource.value === 'upload' && useMuse.value && (reference.value?.file.size ?? 0) > 50 * 1024 * 1024,
        field: 'reference', message: 'Muse 参考视频最多50MB，请压缩完整视频后上传。' },
      { when: referenceSource.value === 'link' && !referenceLinkUrl.value.trim(), field: 'reference', message: '请粘贴抖音视频链接。' },
      { when: referenceSource.value === 'link' && !!linkFormatError.value, field: 'reference', message: linkFormatError.value },
      { when: !!referenceError.value, field: 'reference', message: referenceError.value },
      { when: referenceSource.value === 'upload' && !!reference.value && referenceMetadata.value === undefined, field: 'reference', message: '正在读取视频规格，请稍候。' },
    ],
    [
      { when: !selectedProduct.value, field: 'product', message: '请选择目标商品。' },
      { when: !choosingProduct.value && !photos.value.length, field: 'gallery', message: '请补充至少一张商品参考图。' },
      { when: !choosingProduct.value && useCardModel.value && (!cardModelSupported.value || !selectedCard.value),
        field: 'cardModel', message: cardModelSupported.value ? '请选择一张同款商品卡图片。' : '当前服务暂不支持商品卡模特，请重新选择出镜方式。' },
      { when: !choosingProduct.value && preserveSourcePeople.value && !sourcePeopleSupported.value,
        field: 'portraitTerms', message: '当前服务暂不支持保留原片模特，请重新选择出镜方式。' },
      { when: !choosingProduct.value && !productPeopleMode.value && !preserveSourcePeople.value && portraitMissing,
        field: 'portrait', message: usePhotoPortrait.value ? '请上传已授权的成年人像图。' : '请填写有效的方舟人像 ID 和名称。' },
      { when: !choosingProduct.value && portraitTermsRequired.value && !portraitTerms.value, field: 'portraitTerms', message: '请确认人物素材的使用授权。' },
    ],
    [{ when: !!rangeError.value, field: 'options', message: rangeError.value }],
  ];
  return issues[step]?.find(issue => issue.when);
}
function validateStep(step: number) {
  setupIssue.value = stepIssue(step);
  return !setupIssue.value;
}
const canContinue = computed(() => !busy.value && !linkBusy.value && !productsPending.value
  && !!bindingId.value && !!awemeId.value && !stepIssue(setupStep.value));
const productsPending = computed(() => choosingProduct.value && productsLoading.value);
function back() {
  if (setupStep.value === 1 && configuring.value) configuring.value = false;
  else goToStep(setupStep.value - 1);
}
function goToStep(next: number) {
  if (busy.value || next < 0 || next === setupStep.value || next > furthestStep.value) return;
  if (next > setupStep.value) { void continueSetup(); return; }
  setupIssue.value = undefined;
  setupError.value = '';
  setupStep.value = next;
}
async function importReferenceLink() {
  if (referenceLinkAssetId.value) return referenceLinkAssetId.value;
  const extractedLinkUrl = extractedReferenceLinkUrl.value;
  if (!extractedLinkUrl || !rights.value) throw new Error(invalidShareLink);
  const linkId = importId;
  const binding = bindingId.value;
  const useEngine = isHappyWan.value;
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
      throw new Error('未取得公开视频，请重试或更换链接。');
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
const canCancel = ref(false);
let pendingUpload: AbortController | undefined;
function cancelUpload() {
  pendingUpload?.abort();
}

async function prepareReference() {
  if (referenceSource.value === 'link') {
    uploadProgress.value = { label: '正在获取并检查参考视频', percent: -1 };
    await importReferenceLink();
  } else if (referenceSource.value === 'library' && libraryVideo.value && !referenceLinkAssetId.value) {
    uploadProgress.value = { label: '正在检查素材库视频规格', percent: -1 };
    const item = libraryVideo.value;
    const id = importId;
    const result = await importRemakeLibrary(bindingId.value, id, item.id, rights.value);
    if (id !== importId) return;
    const duration = result.durationSeconds || item.durationSec;
    const width = result.width || item.width, height = result.height || item.height;
    referenceMetadata.value = duration && width && height ? { duration, width, height } : null;
    if (referenceError.value) throw new Error(referenceError.value);
    referenceLinkAssetId.value = result.assetId;
  } else if (reference.value && !reference.value.assetId) {
    await upload(reference.value, 'video', '上传参考视频');
  }
}

async function upload(session: RemakeUpload, kind: 'video' | 'image', label: string) {
  if (session.assetId) return session.assetId;
  uploadProgress.value = { label, percent: 0 };
  const controller = new AbortController();
  pendingUpload = controller;
  canCancel.value = true;
  try {
    const result = await uploadRemakeMedia(session, kind, bindingId.value, percent => {
      uploadProgress.value = { label: percent === 100 ? '正在校验' + label.replace(/^上传/, '') : label, percent };
    }, controller.signal);
    if (controller.signal.aborted) throw new Error('上传已取消');
    return result;
  } catch (cause) {
    if (controller.signal.aborted) throw new Error('上传已取消，可重试或重新选择。');
    throw cause;
  } finally {
    pendingUpload = undefined;
    canCancel.value = false;
  }
}

async function createWithReminder(input: RemakeInput) {
  const current = () => alive && input.requestId === requestId && bindingId.value === input.bindingId;
  let result = await createRemake(input);
  while (current() && (result.stage === 'duplicate_active' || result.stage === 'duplicate_receipt_pending')) {
    const pending = result.stage === 'duplicate_receipt_pending';
    try {
      await ElMessageBox.confirm(pending
        ? '相同任务的提交回执尚未确认，未重复创建。请先查看原任务进度。'
        : '相同素材和设置的任务正在处理。再次新建将分别生成，成功交付后分别扣分。',
      pending ? '原任务回执待核对' : '已有相同复刻任务', {
        confirmButtonText: pending ? '查看原任务' : '仍要新建', cancelButtonText: pending ? '返回修改' : '查看原任务',
        distinguishCancelAndClose: true, closeOnClickModal: false, autofocus: false, type: 'warning',
      });
    } catch (action) {
      if (action === 'cancel' && !pending && current()) await openTask(result.id);
      else if (action !== 'cancel' && action !== 'close') throw action;
      return;
    }
    if (!current()) return;
    if (pending) { await openTask(result.id); return; }
    result = await createRemake(input, result.id);
  }
  return current() ? result : undefined;
}

async function continueSetup() {
  if (busy.value || linkBusy.value || productsPending.value || !sourceMatchingReady.value || !bindingId.value || !awemeId.value) return;
  const binding = bindingId.value, aweme = awemeId.value;
  const sameAccount = () => alive && binding === bindingId.value && aweme === awemeId.value;
  const current = setupStep.value;
  for (let step = 0; step <= current; step++) {
    if (!validateStep(step)) { setupStep.value = step; return; }
  }
  if (choosingProduct.value) {
    configuring.value = true;
    return;
  }
  const product = selectedProduct.value, kling = usePhotoPortrait.value, peopleMode = productPeopleMode.value;
  const preserve = preserveSourcePeople.value;
  const portraitTermsConfirmed = portraitTermsRequired.value && portraitTerms.value;
  busy.value = true;
  setupError.value = '';
  try {
    try { await prepareReference(); }
    catch (cause) {
      if (!sameAccount()) return;
      setupStep.value = 0;
      setupIssue.value = { field: 'reference', message: message(cause) };
      return;
    }
    if (!sameAccount()) return;
    if (current === 0) {
      setupStep.value = 1;
      furthestStep.value = Math.max(furthestStep.value, 1);
      return;
    }
    if (!product) return;
    const referenceId = referenceSource.value === 'upload' ? reference.value?.assetId : referenceLinkAssetId.value;
    if (!referenceId) {
      setupStep.value = 0;
      setupIssue.value = { field: 'reference', message: '未获取参考视频，请重试。' };
      return;
    }
    const uploadIds: string[] = [];
    let portraitImageId: string | undefined;
    try {
      for (const photo of photos.value) {
        if (photo.upload) uploadIds.push(await upload(photo.upload, 'image', '上传商品参考图'));
      }
      if (!peopleMode && !preserve && kling && portraitImage.value) {
        portraitImageId = await upload(portraitImage.value, 'image', '上传人物图');
      }
    } catch (cause) {
      if (!sameAccount()) return;
      setupStep.value = 1;
      setupIssue.value = { field: photos.value.some(item => item.upload && !item.upload.assetId) ? 'gallery' : 'portrait',
        message: message(cause) };
      return;
    }
    if (!sameAccount()) return;
    if (current === 1) {
      setupStep.value = furthestStep.value = 2;
      return;
    }
    const gallery = edited.value || useCardModel.value ? { catalogUrls: cardPhotos.value.map(item => item.src), uploadIds,
      cardModelUrl: useCardModel.value ? selectedCard.value?.src : undefined,
      allowGeneratedActor: allowGeneratedActor.value || undefined,
      allowAlternateCard: allowAlternateCard.value || undefined } : undefined;
    uploadProgress.value = undefined;
    const result = await createWithReminder({ requestId, bindingId: binding, awemeId: aweme,
      productId: product.qcProductId, referenceId, gallery,
      portraitId: peopleMode || preserve || kling ? undefined : portraitId.value,
      portraitName: peopleMode || preserve || kling ? undefined : portraitName.value, portraitImageId,
      productPeopleMode: peopleMode, preserveSourcePeople: preserve || undefined, rightsConfirmed: rights.value,
      portraitTermsConfirmed, followSource: true,
      remake: isHappyWan.value ? { ...remake.value, ...sourceSound.value, preview: false, start: remake.value.start || 0,
        processPlatformOverlay: undefined,
        mode: !preserve && remake.value.mode === 'edit' && adaptEdit.value ? 'auto' : remake.value.mode,
        end: remake.value.end || undefined, seconds: remake.value.seconds || undefined } : undefined });
    if (!result) return;
    requestId = crypto.randomUUID();
    lastDraft.value = { id: result.id, portrait: portraitMode.value, cardUrl: cardModelUrl.value,
      generateIfEmpty: useCardModel.value ? allowGeneratedActor.value : generateIfEmpty.value };
    generateIfEmpty.value = true;
    portraitMode.value = 'auto';
    portraitTerms.value = false;
    configuring.value = false;
    setupStep.value = furthestStep.value = 0;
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
  lastDraft.value = undefined;
  changePanel('new');
  await loadCapability();
}
function resetSetup() {
  selectReference();
  libraryVideo.value = undefined;
  linkChoices.value = [];
  rights.value = false;
  portraitTerms.value = false;
  portraitMode.value = 'auto';
  portraitImage.value = undefined;
  portraitId.value = portraitName.value = '';
  configuring.value = false;
  setupStep.value = 0;
  Object.assign(remake.value, { mode: 'auto', audio: 'auto', orientation: 'source', instruction: '',
    ...defaultSound, start: '', end: '', seconds: '' });
  selectedProduct.value = undefined;
}
async function adjustSource() {
  const draft = lastDraft.value;
  if (!draft || draft.id !== task.value?.id) {
    // Never present a different, still mounted draft as this history entry.
    resetSetup();
    await newTask();
    return;
  }
  portraitMode.value = draft.portrait;
  cardModelUrl.value = draft.cardUrl;
  generateIfEmpty.value = draft.generateIfEmpty;
  portraitTerms.value = false;
  configuring.value = true;
  setupStep.value = furthestStep.value = 1;
  await newTask();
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
  if (previous?.id === result.id && inProgress.has(previous.phase) && ['SUCCEEDED', 'FAILED'].includes(result.phase)) {
    requestInboxRefresh();
  }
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
    again = inProgress.has(result.phase) && !sceneChange.value;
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
    const result = await confirmTemplateRemake(id, quote.points, !!sceneChange.value);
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
    await ElMessageBox.confirm(`${repair}保留已审核的 ${quote.retainedSeconds} 秒，只生成剩余 ${quote.remainingSeconds} 秒。预计 ${formatPoints(quote.points)} 积分。`,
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
onMounted(() => {
  if (props.initialTask) void openTask(props.initialTask);
  else void loadCapability();
});
onUnmounted(() => { ++linkRevision; importId = crypto.randomUUID(); alive = false; clearTimeout(poll); });
</script>

<style src="./video-remake.css"></style>
