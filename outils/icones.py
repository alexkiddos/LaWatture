#!/usr/bin/env python3
# Icônes PWA à partir du logo fourni (JPEG 1024, carré arrondi sur fond blanc).
# Le contour suit la forme réelle du logo (pixels non blancs), rogné de 4 px pour ôter le liseré clair du JPEG.
import sys
import numpy as np
from PIL import Image, ImageFilter
# Usage : python3 outils/icones.py outils/logo-source.jpg assets
src, out = sys.argv[1], sys.argv[2]
im = Image.open(src).convert('RGB')
sq = im.crop((41, 42, 983, 984))                     # carré arrondi mesuré dans l'image (51…973), plus 10 px de fond blanc autour
S = sq.size[0]
NAVY = (1, 32, 88)
a = np.array(sq).astype(int)
inside = Image.fromarray(((a.sum(2) < 690) * 255).astype('uint8'))
# on remplit les trous (le pin blanc est à l'intérieur) : composante extérieure = blanc relié aux bords
from PIL import ImageDraw
outside = inside.copy(); ImageDraw.floodfill(outside, (0, 0), 128); ImageDraw.floodfill(outside, (S - 1, 0), 128)
ImageDraw.floodfill(outside, (0, S - 1), 128); ImageDraw.floodfill(outside, (S - 1, S - 1), 128)
mask = Image.fromarray(((np.array(outside) != 128) * 255).astype('uint8'))
mask = mask.filter(ImageFilter.MinFilter(9)).filter(ImageFilter.GaussianBlur(1.2))
any_ = sq.convert('RGBA'); any_.putalpha(mask); any_ = any_.crop((6, 6, S - 6, S - 6))
full = Image.new('RGB', (S, S), NAVY); full.paste(sq, (0, 0), mask); full = full.crop((10, 10, S - 10, S - 10))   # pleine page, sans marge
def save(img, size, name):
    img.resize((size, size), Image.LANCZOS).save(f'{out}/{name}', optimize=True)
for size, name in [(192, 'icon-192.png'), (512, 'icon-512.png'), (32, 'logo-compact-32.png'), (64, 'logo-compact-64.png'), (192, 'logo-compact-192.png')]:
    save(any_, size, name)
save(full, 512, 'icon-maskable-512.png')
save(full, 180, 'apple-touch-icon.png')
