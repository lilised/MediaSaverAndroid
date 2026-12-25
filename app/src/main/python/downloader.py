import os, re, json, glob, threading
import yt_dlp

OUTPUT_DIR = ""
TMP_DIR = ""
STATE = {"percent": 0, "message": "آماده"}
CANCEL_EVENT = threading.Event()
STATE_LOCK = threading.Lock()

def set_output_dir(path):
    global OUTPUT_DIR, TMP_DIR
    OUTPUT_DIR = path
    TMP_DIR = os.path.join(path, "_tmp")
    os.makedirs(TMP_DIR, exist_ok=True)

def cancel():
    CANCEL_EVENT.set()

def clear_cancel():
    CANCEL_EVENT.clear()

def set_progress(percent, message):
    with STATE_LOCK:
        STATE["percent"] = int(percent)
        STATE["message"] = message

def get_progress():
    with STATE_LOCK:
        return json.dumps(STATE, ensure_ascii=False)

def safe_name(name):
    name = re.sub(r'[\\/:*?"<>|\r\n]+', '_', str(name or 'video')).strip()
    name = re.sub(r'\s+', ' ', name)
    return (name[:55] or 'video')

def to_persian(n):
    return str(n).translate(str.maketrans('0123456789', '۰۱۲۳۴۵۶۷۸۹'))

def valid(url):
    return bool(re.match(
        r'(https?://)?([a-z0-9-]+\.)*(youtube\.com|youtu\.be|instagram\.com|instagr\.am)/.+',
        url, re.I
    ))

def detect_platform(url):
    if re.search(r'(youtube\.com|youtu\.be)', url, re.I):
        return 'youtube'
    if re.search(r'(instagram\.com|instagr\.am)', url, re.I):
        return 'instagram'
    return ''

def file_tag_from_label(label):
    s = str(label).translate(str.maketrans('۰۱۲۳۴۵۶۷۸۹', '0123456789'))
    m = re.search(r'(\d{3,4})p', s)
    return (m.group(1) + 'p') if m else 'best'

def estimate_size(f, duration):
    if not f: return None
    if f.get('filesize'): return int(f['filesize'])
    if f.get('filesize_approx'): return int(f['filesize_approx'])
    tbr = f.get('tbr')
    if tbr and duration: return int(tbr * 1000 / 8 * duration)
    return None

def pick_video_for(formats, target_h):
    cands = []
    for f in formats:
        if f.get('vcodec', 'none') == 'none': continue
        h = f.get('height')
        if not h: continue
        score = (
            0 if h == target_h else 1,
            abs(h - target_h),
            0 if f.get('ext') == 'mp4' else 1,
            0 if 'avc1' in str(f.get('vcodec','')) else 1,
            0 if f.get('acodec','none') == 'none' else 1,
            -(f.get('tbr') or 0),
        )
        cands.append((score, f))
    if not cands: return None
    cands.sort(key=lambda x: x[0])
    return cands[0][1]

def pick_best_video(formats):
    cands = []
    for f in formats:
        if f.get('vcodec', 'none') == 'none': continue
        h = f.get('height') or 0
        score = (
            0 if f.get('ext') == 'mp4' else 1,
            -h,
            -(f.get('tbr') or 0),
            0 if f.get('acodec','none') != 'none' else 1,
        )
        cands.append((score, f))
    if not cands: return None
    cands.sort(key=lambda x: x[0])
    return cands[0][1]

def pick_best_audio(formats):
    cands = []
    for f in formats:
        if f.get('acodec','none') == 'none' or f.get('vcodec','none') != 'none': continue
        score = (0 if f.get('ext') in ('m4a','mp4') else 1, -(f.get('abr') or f.get('tbr') or 0))
        cands.append((score, f))
    if not cands:
        for f in formats:
            if f.get('acodec','none') != 'none':
                cands.append(((2, 0), f))
    if not cands: return None
    cands.sort(key=lambda x: x[0])
    return cands[0][1]

def _make_opts(platform='', client_list=None, use_cookies=False):
    opts = {
        'quiet': True,
        'no_warnings': True,
        'noplaylist': True,
        'socket_timeout': 60,
        'retries': 3,
        'fragment_retries': 3,
        'extractor_retries': 2,
        'overwrites': True,
    }
    if platform == 'youtube' and client_list:
        opts['extractor_args'] = {'youtube': {'player_client': client_list}}
    if platform == 'instagram':
        opts['http_headers'] = {
            'User-Agent': 'Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 '
                          '(KHTML, like Gecko) Chrome/122.0.0.0 Mobile Safari/537.36'
        }
    if use_cookies and OUTPUT_DIR:
        ck = os.path.join(OUTPUT_DIR, 'cookies.txt')
        if os.path.exists(ck):
            opts['cookiefile'] = ck
    return opts

def _has_real_video(info):
    for f in (info.get('formats') or []):
        if f.get('vcodec', 'none') != 'none':
            return True
    return False

def extract_info_smart(url):
    """اولویت دقیقاً مثل نسخه ویندوز (پیش‌فرض، بدون کوکی)، سپس کلاینت‌های سازگار با موبایل"""
    platform = detect_platform(url)
    attempts = [
        # 1) دقیقاً رفتار ویندوز: بدون تحمیل کلاینت و بدون کوکی
        (platform, None, False),
        # 2) کلاینت‌های بدون نیاز به JS runtime در اندروید
        ('youtube', ['android_vr', 'tv_simply', 'ios'], False) if platform == 'youtube' else None,
        # 3) با کوکی و کلاینت‌های موبایلی
        ('youtube', ['android_vr', 'tv_simply', 'ios'], True) if platform == 'youtube' else None,
        # 4) با کوکی و پیش‌فرض
        (platform, None, True),
    ]
    last_err = None
    for att in attempts:
        if not att: continue
        p, clients, use_ck = att
        opts = _make_opts(p, clients, use_ck)
        opts['skip_download'] = True
        opts['format'] = 'all'
        opts['ignore_no_formats_error'] = True
        try:
            with yt_dlp.YoutubeDL(opts) as ydl:
                info = ydl.extract_info(url, download=False)
            if info and _has_real_video(info):
                return info, platform
        except Exception as ex:
            last_err = ex
            continue
    raise RuntimeError(str(last_err) if last_err else 'هیچ فرمت قابل دانلودی پیدا نشد')

def build_option_from_video(v, audio, audio_size, duration):
    has_audio = v.get('acodec','none') != 'none'
    v_size = estimate_size(v, duration)
    total = None
    if v_size is not None:
        total = v_size + (0 if has_audio else (audio_size or 0))
    a_fmt = '' if has_audio else (audio['format_id'] if audio else '')
    return {
        'v_fmt': v['format_id'],
        'a_fmt': a_fmt,
        'video_size_mb': round(v_size/1048576, 1) if v_size is not None else None,
        'audio_size_mb': round(audio_size/1048576, 1) if (audio_size and not has_audio) else 0,
        'total_size_mb': round(total/1048576, 1) if total is not None else None,
        'has_audio': has_audio,
        'height': v.get('height') or 0,
        'width': v.get('width') or 0,
    }

def probe(url):
    url = (url or '').strip()
    if not url:
        return json.dumps({"error": "لینک خالی است"}, ensure_ascii=False)
    if not valid(url):
        return json.dumps({"error": "لینک یوتیوب یا اینستاگرام معتبر نیست"}, ensure_ascii=False)

    try:
        info, platform = extract_info_smart(url)
    except Exception as ex:
        return json.dumps({"error": str(ex), "platform": detect_platform(url)}, ensure_ascii=False)

    duration = info.get('duration') or 0
    formats = info.get('formats') or []
    audio = pick_best_audio(formats)
    audio_size = estimate_size(audio, duration) if audio else None
    options = []
    seen = set()

    if platform == 'youtube':
        for target in (720, 480):
            v = pick_video_for(formats, target)
            if not v: continue
            actual_h = v.get('height') or target
            if actual_h in seen: continue
            seen.add(actual_h)
            opt = build_option_from_video(v, audio, audio_size, duration)
            if not opt['has_audio'] and not opt['a_fmt']:
                continue
            opt['label'] = 'کیفیت ' + to_persian(actual_h) + 'p'
            options.append(opt)

        if not options:
            v = pick_best_video(formats)
            if v:
                opt = build_option_from_video(v, audio, audio_size, duration)
                if opt['has_audio'] or opt['a_fmt']:
                    h = opt['height']
                    opt['label'] = ('بهترین کیفیت (' + to_persian(h) + 'p)') if h else 'بهترین کیفیت موجود'
                    options.append(opt)
    else:
        v = pick_best_video(formats) if formats else None
        if v:
            opt = build_option_from_video(v, audio, audio_size, duration)
            w, h = opt['width'], opt['height']
            opt['label'] = ('بهترین کیفیت (' + str(w) + 'x' + str(h) + ')') if (w and h) else 'بهترین کیفیت موجود'
            options.append(opt)
        else:
            v_size = info.get('filesize') or info.get('filesize_approx')
            options.append({
                'label': 'بهترین کیفیت موجود',
                'v_fmt': 'best',
                'a_fmt': '',
                'video_size_mb': round(v_size/1048576, 1) if v_size else None,
                'audio_size_mb': 0,
                'total_size_mb': round(v_size/1048576, 1) if v_size else None,
                'has_audio': True,
            })

    if not options:
        return json.dumps({"error": "هیچ فرمت قابل دانلودی پیدا نشد", "platform": platform}, ensure_ascii=False)

    return json.dumps({
        'platform': platform,
        'title': info.get('title') or info.get('id') or 'video',
        'thumbnail': info.get('thumbnail'),
        'duration': duration,
        'options': options,
    }, ensure_ascii=False)

def _download_one(url, fmt, prefix, hook, platform):
    attempts = [
        (platform, None, False),
        ('youtube', ['android_vr', 'tv_simply', 'ios'], False) if platform == 'youtube' else None,
        ('youtube', ['android_vr', 'tv_simply', 'ios'], True) if platform == 'youtube' else None,
        (platform, None, True),
    ]
    last_err = None
    for att in attempts:
        if not att: continue
        p, clients, use_ck = att
        for f in glob.glob(os.path.join(TMP_DIR, prefix + '.*')):
            try: os.remove(f)
            except Exception: pass
        opts = _make_opts(p, clients, use_ck)
        opts['format'] = fmt
        opts['outtmpl'] = os.path.join(TMP_DIR, prefix + '.%(ext)s')
        opts['progress_hooks'] = [hook]
        try:
            with yt_dlp.YoutubeDL(opts) as ydl:
                ydl.download([url])
            cands = glob.glob(os.path.join(TMP_DIR, prefix + '.*'))
            if cands:
                return cands[0]
        except Exception as ex:
            last_err = ex
            continue
    raise RuntimeError(str(last_err) if last_err else 'فایل دانلودشده پیدا نشد')

def download(url, v_fmt, a_fmt, label, title_hint):
    url = (url or '').strip()
    clear_cancel()
    for old in glob.glob(os.path.join(TMP_DIR, '*')):
        try: os.remove(old)
        except Exception: pass

    platform = detect_platform(url)
    try:
        set_progress(5, 'استخراج اطلاعات و آماده‌سازی...')
        info, platform = extract_info_smart(url)
        if CANCEL_EVENT.is_set(): raise RuntimeError('لغو شد')

        title = safe_name(info.get('title') or title_hint or 'video')
        tag = file_tag_from_label(label)
        base_name = title + '_' + tag

        two_parts = bool(a_fmt)
        if two_parts:
            def hook_v(d):
                if CANCEL_EVENT.is_set(): raise RuntimeError('لغو شد')
                if d.get('status') == 'downloading':
                    dl = d.get('downloaded_bytes') or 0
                    tot = d.get('total_bytes') or d.get('total_bytes_estimate') or 1
                    pct = min(45, 5 + (dl / tot) * 40)
                    spd = d.get('speed')
                    spd_s = (' %.1fMB/s' % (spd/1048576)) if spd else ''
                    set_progress(pct, 'دانلود ویدیو... %d%%%s' % (int((dl/tot)*100), spd_s))
                elif d.get('status') == 'finished':
                    set_progress(50, 'ویدیو تمام شد، حالا دانلود صدا...')

            v_path = _download_one(url, v_fmt, 'vid', hook_v, platform)
            if CANCEL_EVENT.is_set(): raise RuntimeError('لغو شد')

            def hook_a(d):
                if CANCEL_EVENT.is_set(): raise RuntimeError('لغو شد')
                if d.get('status') == 'downloading':
                    dl = d.get('downloaded_bytes') or 0
                    tot = d.get('total_bytes') or d.get('total_bytes_estimate') or 1
                    pct = min(88, 50 + (dl / tot) * 38)
                    spd = d.get('speed')
                    spd_s = (' %.1fMB/s' % (spd/1048576)) if spd else ''
                    set_progress(pct, 'دانلود صدا... %d%%%s' % (int((dl/tot)*100), spd_s))
                elif d.get('status') == 'finished':
                    set_progress(90, 'آماده ادغام...')

            a_path = _download_one(url, a_fmt, 'aud', hook_a, platform)
            if CANCEL_EVENT.is_set(): raise RuntimeError('لغو شد')
        else:
            def hook_v(d):
                if CANCEL_EVENT.is_set(): raise RuntimeError('لغو شد')
                if d.get('status') == 'downloading':
                    dl = d.get('downloaded_bytes') or 0
                    tot = d.get('total_bytes') or d.get('total_bytes_estimate') or 1
                    pct = min(88, 5 + (dl / tot) * 83)
                    spd = d.get('speed')
                    spd_s = (' %.1fMB/s' % (spd/1048576)) if spd else ''
                    set_progress(pct, 'دانلود... %d%%%s' % (int((dl/tot)*100), spd_s))
                elif d.get('status') == 'finished':
                    set_progress(90, 'آماده ذخیره...')

            v_path = _download_one(url, v_fmt, 'vid', hook_v, platform)
            a_path = ''

        set_progress(92, 'پردازش نهایی...')
        return json.dumps({
            'video_file': v_path,
            'audio_file': a_path,
            'base_name': base_name,
        }, ensure_ascii=False)

    except Exception as ex:
        return json.dumps({"error": str(ex)}, ensure_ascii=False)