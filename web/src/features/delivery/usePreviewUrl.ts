import { ref, watch } from 'vue';

// Compare files, never send a URL with its signature removed. Keep query parameters
// that identify an object/version, a crop or a frame on the same endpoint.
function fileKey(url: string) {
  const query = url.indexOf('?');
  if (query < 0 || /^(data|blob):/i.test(url)) return url;
  const path = url.slice(0, query);
  const params = new URLSearchParams(url.slice(query + 1));
  for (const key of [...params.keys()]) {
    if (/^(expires|signature|ossaccesskeyid|security-token|x-(expires|signature)|x-(oss|amz)-(date|expires|signature|credential|security-token))$/i.test(key)) {
      params.delete(key);
    }
  }
  // The local media endpoint signs tenant|object|expiry, not the path itself.
  const token = params.get('token');
  if (path.endsWith('/creative/media') && token) {
    params.set('token', token.replace(/\|\d+\.[^|]+$/, ''));
  }
  return params.size ? path + '?' + params.toString() : path;
}

/** Pin only the currently displayed file. Reopening it uses the latest signed URL. */
export function usePreviewUrl(scope: () => string, source: () => string | undefined) {
  const url = ref('');
  let failed = false;
  watch([scope, source], ([selection, latest], [previous]) => {
    if (selection !== previous || failed || fileKey(latest || '') !== fileKey(url.value)) {
      url.value = latest || '';
      failed = false;
    }
  }, { immediate: true });

  function retryWithLatest() {
    const latest = source();
    if (latest && latest !== url.value) {
      url.value = latest;
      failed = false;
      return true;
    }
    failed = true; // Retry on the next renewal, not repeatedly against a broken URL.
    return false;
  }
  return { url, retryWithLatest };
}
