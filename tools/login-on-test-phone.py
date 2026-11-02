#!/usr/bin/env python3
"""Normal authorized UI login. Credentials read with getpass, never logged or stored."""
import subprocess,getpass,xml.etree.ElementTree as E,re

def run(*a):return subprocess.check_output(a,stderr=subprocess.STDOUT).decode()
def dump():
 run('adb','shell','uiautomator','dump','/sdcard/repair-prelogin.xml')
 return E.fromstring(run('adb','shell','cat','/sdcard/repair-prelogin.xml'))
def tap(n):
 a,b,c,d=map(int,re.findall(r'\d+',n.get('bounds')))
 run('adb','shell','input','tap',str((a+c)//2),str((b+d)//2))
def fields(root):
 return sorted([n for n in root.iter('node') if n.get('class')=='android.widget.EditText'],key=lambda n:int(re.findall(r'\d+',n.get('bounds'))[1]))
run('adb','shell','am','start','-n','net.coolhome.companion/.LoginActivity')
assert len(fields(dump()))==2,'Login screen not active; no credentials entered'
email=getpass.getpass('Email (hidden): ');password=getpass.getpass('Password (hidden): ')
for index,value in enumerate([email,password]):
 # Re-measure after every keyboard/scroll transition instead of reusing old coordinates.
 current=fields(dump());assert len(current)==2,'Login form changed; no further input'
 tap(current[index]);run('adb','shell','input','keycombination','113','29');run('adb','shell','input','keyevent','67')
 subprocess.run(['adb','shell','input','text',value],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL,check=True)
 run('adb','shell','input','keyevent','BACK')
email=None;password=None;value=None
root=dump();check=next(n for n in root.iter('node') if n.get('class')=='android.widget.CheckBox')
if check.get('checked')!='true':tap(check)
root=dump();button=next(n for n in root.iter('node') if n.get('class')=='android.widget.Button' and n.get('text')=='Login')
tap(button)
print('Normal login submitted once. Credentials were not logged or saved.')
