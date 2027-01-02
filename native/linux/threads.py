# fork 后父进程退出，子进程再开很多线程，同时启动程序、读写文件
import os,threading,subprocess,signal,time
signal.signal(signal.SIGALRM,lambda *a:os.stat('/etc')); signal.setitimer(signal.ITIMER_REAL,.002,.002)
r,w=os.pipe()
if os.fork()==0:
    if os.fork(): os._exit(0)
    signal.signal(signal.SIGALRM,lambda *a:os.stat('/etc')); signal.setitimer(signal.ITIMER_REAL,.002,.002); time.sleep(.1); bad=[]
    def work(i):
        for j in range(25):
            f='/tmp/mt%d'%i; open(f,'w').write('%d-%d'%(i,j)*50)
            if open(f).read()!='%d-%d'%(i,j)*50: bad.append('file')
            if j%5==0 and subprocess.run(['/bin/echo',str(i)],capture_output=True).stdout.strip()!=str(i).encode(): bad.append('echo')
    for k in range(3):
        t=[threading.Thread(target=work,args=(i,)) for i in range(24)]; [x.start() for x in t]; [x.join() for x in t]
    signal.setitimer(signal.ITIMER_REAL,0); os.write(w,('threads bad %s'%bad).encode()); os._exit(0)
os.close(w); signal.setitimer(signal.ITIMER_REAL,0); print(os.read(r,999).decode() or 'threads DIED')
