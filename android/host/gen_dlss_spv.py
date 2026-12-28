#!/usr/bin/env python3
"""Compile GSR2 and DLSS/FSR1 compute shaders into C SPIR-V header arrays using NDK glslc."""
import pathlib
import subprocess
import sys


def compile_shader(glslc: str, shader: pathlib.Path, extra_args: list[str]) -> str:
    cmd = [glslc, '-O', '--target-env=vulkan1.1', *extra_args, '-mfmt=num', str(shader), '-o', '-']
    res = subprocess.run(cmd, check=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
    return res.stdout.strip()


def write_if_changed(path: pathlib.Path, text: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    if path.exists() and path.read_text(encoding='utf-8') == text:
        return
    path.write_text(text, encoding='utf-8')


def main() -> int:
    if len(sys.argv) != 5:
        print(f'usage: {sys.argv[0]} <glslc> <repo_root> <out_gsr2_h> <out_fsr_h>', file=sys.stderr)
        return 2
    glslc = sys.argv[1]
    root = pathlib.Path(sys.argv[2])
    out_gsr2 = pathlib.Path(sys.argv[3])
    out_fsr = pathlib.Path(sys.argv[4])

    gsr2_dir = root / 'dm/gfx/vk_android/gsr2'
    fsr_dir = root / 'dm/gfx/vk_android/fsr'
    fsr1_inc = root / 'dm/third_party/fidelityfx-fsr1'

    gsr2_parts = [
        '// Auto-generated from dm/gfx/vk_android/gsr2/gsr2_{convert,activate,upscale}.comp via NDK glslc.',
        '#pragma once',
        '#include <stdint.h>',
    ]
    for name, sym in [
        ('gsr2_convert.comp', 'vka_gsr2_convert'),
        ('gsr2_activate.comp', 'vka_gsr2_activate'),
        ('gsr2_upscale.comp', 'vka_gsr2_upscale'),
    ]:
        words = compile_shader(glslc, gsr2_dir / name, [])
        gsr2_parts.append(f'static const uint32_t {sym}[] = {{\n{words}\n}};')
    write_if_changed(out_gsr2, '\n'.join(gsr2_parts) + '\n')

    fsr_parts = [
        '// Auto-generated from dm/gfx/vk_android/fsr/dlss_{prep,easu,rcas,copy}.comp via NDK glslc.',
        '#pragma once',
        '#include <stdint.h>',
    ]
    for name, sym in [
        ('dlss_prep.comp', 'vka_dlss_prep'),
        ('dlss_easu.comp', 'vka_dlss_easu'),
        ('dlss_rcas.comp', 'vka_dlss_rcas'),
        ('dlss_copy.comp', 'vka_dlss_copy'),
    ]:
        words = compile_shader(glslc, fsr_dir / name, ['-I', str(fsr1_inc)])
        fsr_parts.append(f'static const uint32_t {sym}[] = {{\n{words}\n}};')
    write_if_changed(out_fsr, '\n'.join(fsr_parts) + '\n')
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
