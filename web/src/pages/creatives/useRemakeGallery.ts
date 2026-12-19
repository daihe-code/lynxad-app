import { computed, onUnmounted, ref, watch, type Ref } from 'vue';
import type { CreationProduct } from '@/features/delivery/creationApi';
import type { RemakeUpload } from '@/features/creative/videoRemakeApi';

interface Photo {
  src: string;
  upload?: RemakeUpload;
}

export function catalogImages(product: CreationProduct, limit: number) {
  const urls = [product.imageUrl, ...(product.imageUrls ?? [])].map(url => url?.trim() || '').filter(url => {
    if (!/^https:\/\//i.test(url) || url.length > 4096 || url.includes('#')) return false;
    try {
      const parsed = new URL(url);
      return !parsed.username && !parsed.password && !parsed.port;
    } catch { return false; }
  });
  return [...new Set(urls)].slice(0, limit);
}

export function useRemakeGallery(product: Ref<CreationProduct | undefined>, limit: Ref<number>) {
  const photos = ref<Photo[]>([]);
  const photoError = ref('');
  const original = computed(() => product.value ? catalogImages(product.value, limit.value) : []);
  const edited = computed(() => photos.value.length !== original.value.length
    || photos.value.some((photo, index) => photo.src !== original.value[index]));
  function release(photo: Photo) {
    if (photo.upload) URL.revokeObjectURL(photo.src);
  }
  function resetPhotos() {
    photos.value.forEach(release);
    photos.value = original.value.map(src => ({ src }));
    photoError.value = '';
  }
  watch([() => product.value?.qcProductId, limit], resetPhotos, { immediate: true });
  onUnmounted(() => photos.value.forEach(release));
  function removePhoto(index: number) {
    release(photos.value.splice(index, 1)[0]);
    photoError.value = '';
  }
  function supplement(event: Event) {
    const input = event.target as HTMLInputElement;
    const files = Array.from(input.files ?? []);
    input.value = '';
    if (!files.length) return;
    if (files.length + photos.value.length > limit.value) {
      photoError.value = '商品参考图最多 ' + limit.value + ' 张，请先移除不需要的图片。';
      return;
    }
    if (files.some(file => !/\.(jpe?g|png|webp)$/i.test(file.name) || !file.size || file.size > 10 * 1024 * 1024)) {
      photoError.value = '请选择 JPG、PNG 或 WebP 图片，每张不超过 10 MB。';
      return;
    }
    photoError.value = '';
    for (const file of files) {
      photos.value.push({ src: URL.createObjectURL(file), upload: { file, requestId: crypto.randomUUID(), nextChunk: 0 } });
    }
  }
  return { photos, photoError, edited, resetPhotos, removePhoto, supplement };
}
