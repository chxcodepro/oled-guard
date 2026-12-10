# 把 classes.dex 加进 aapt2 生成的 APK，其余条目保持原压缩方式
# （resources.arsc 必须保持不压缩，否则 targetSdk>=30 装不上）
# 用法: python -I apkadd.py <输入apk> <dex目录> <输出apk>
import os
import sys
import zipfile


def main():
    src, dex_dir, dst = sys.argv[1], sys.argv[2], sys.argv[3]
    with zipfile.ZipFile(src) as zin, zipfile.ZipFile(dst, 'w') as zout:
        for info in zin.infolist():
            data = zin.read(info.filename)
            zi = zipfile.ZipInfo(info.filename, date_time=info.date_time)
            zi.compress_type = info.compress_type
            zi.external_attr = info.external_attr
            zout.writestr(zi, data)
        for name in sorted(os.listdir(dex_dir)):
            if name.endswith('.dex'):
                zout.write(os.path.join(dex_dir, name), name, compress_type=zipfile.ZIP_DEFLATED)


if __name__ == '__main__':
    main()
