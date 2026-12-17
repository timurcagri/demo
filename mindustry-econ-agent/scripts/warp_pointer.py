#!/usr/bin/env python3
"""Moves the X11 pointer (no xdotool needed), so the game's hover tooltip does not appear in recordings.
usage: warp_pointer.py <display, e.g. :99> <x> <y>"""
import ctypes, sys
x11 = ctypes.CDLL("libX11.so.6")
x11.XOpenDisplay.restype = ctypes.c_void_p
d = ctypes.c_void_p(x11.XOpenDisplay(sys.argv[1].encode()))
x11.XWarpPointer(d, 0, x11.XDefaultRootWindow(d), 0, 0, 0, 0, int(sys.argv[2]), int(sys.argv[3]))
x11.XFlush(d)
