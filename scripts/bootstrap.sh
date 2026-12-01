#!/data/data/com.termux/files/usr/bin/bash
# First-run bootstrap: install sshd and authorize the laptop key.
yes | pkg update -y -o Dpkg::Options::=--force-confnew
pkg install -y openssh
mkdir -p ~/.ssh && chmod 700 ~/.ssh
cat /sdcard/hs/laptop_key.pub >> ~/.ssh/authorized_keys
chmod 600 ~/.ssh/authorized_keys
sshd
echo BOOTSTRAP_OK > /sdcard/hs/bootstrap.done
