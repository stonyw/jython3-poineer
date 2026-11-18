# probes: hits
hits = []
match 5:
    case 1:
        hits.append('one')
    case [x]:
        hits.append('list')
assert hits == ['one'], 'no case matched'
