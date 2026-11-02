#!/usr/bin/env python3
"""Verify the independent login UI without entering credentials or submitting a request."""
import subprocess,xml.etree.ElementTree as E,pathlib

def run(*args):return subprocess.check_output(args,stderr=subprocess.STDOUT).decode()
run('adb','shell','am','start','-n','net.coolhome.companion/.LoginActivity')
run('adb','shell','uiautomator','dump','/sdcard/repair-ui-smoke.xml')
root=E.fromstring(run('adb','shell','cat','/sdcard/repair-ui-smoke.xml'))
labels={n.get('text','') for n in root.iter('node')}
assert {'Welcome to','Philips Coolhome','Login','Forget password'}.issubset(labels),'Expected login UI not visible (a signed-in session may already exist)'
print('PASS login screen visible. No credentials read, entered, logged or submitted.')
