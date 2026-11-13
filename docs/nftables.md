# nftables

The firewall limits connections per IP address, which the server doesn't: at most 16 open, and 20 new ones at once, then one every 5 seconds.

`/etc/nftables.d/sshc.nft`, for port 2222:

```
table inet sshc {
    set per_ip4 { type ipv4_addr; size 65535; flags dynamic; }
    set per_ip6 { type ipv6_addr; size 65535; flags dynamic; }
    set rate4 { type ipv4_addr; size 65535; flags dynamic; timeout 2m; }
    set rate6 { type ipv6_addr; size 65535; flags dynamic; timeout 2m; }

    chain input {
        type filter hook input priority filter; policy accept;
        iif lo accept
        tcp dport 2222 ct state new add @rate4 { ip saddr limit rate over 12/minute burst 20 packets } drop
        tcp dport 2222 ct state new add @rate6 { ip6 saddr limit rate over 12/minute burst 20 packets } drop
        tcp dport 2222 ct state new add @per_ip4 { ip saddr ct count over 16 } reject with tcp reset
        tcp dport 2222 ct state new add @per_ip6 { ip6 saddr ct count over 16 } reject with tcp reset
    }
}
```

```
sudo nft -c -f /etc/nftables.d/sshc.nft   # check
sudo nft -f /etc/nftables.d/sshc.nft      # load
sudo nft list table inet sshc             # show
sudo nft delete table inet sshc           # remove
```
