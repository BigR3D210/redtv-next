const fs = require('node:fs');
const path = require('node:path');
const assert = require('node:assert/strict');
const html = fs.readFileSync(path.join(__dirname, '../../main/assets/remote.html'), 'utf8');
const script = html.split('<script>')[1].split('</script>')[0];
const fixtures = [
  { id:'nba', name:'NBA TV', category:'Sports' },
  { id:'nba2', name:'US: NBA2 | HD', category:'Sports' },
  { id:'bay', name:'GreenBay News', category:'Local News' },
  { id:'w', name:'WNBA Basketball', category:'Sports' },
  { id:'cat', name:'Spurs vs Lakers', category:'US | NBA' },
  { id:'game', name:'NBA2K Tournament', category:'Gaming' },
  { id:'renamed', name:'Basketball', category:'Sports', searchExcluded:true },
  { id:'wlp', name:'WNBALEAGUEPASS Basketball', category:'Sports' },
];
const evaluate = new Function('channels', '$', script.substring(script.indexOf('function shown()'), script.indexOf('function render()')) + '\nreturn shown();');
function ids(query){
  return evaluate(fixtures, selector => selector === '#search' ? {value:query} : {checked:false}).map(c=>c.id);
}
assert.deepEqual(ids('nba'), ['nba','nba2','cat']);
assert.deepEqual(ids('NBA Spurs'), ['cat']);
assert.deepEqual(ids('basketball'), []);
assert.deepEqual(ids('GreenB'), ['bay']);
assert.equal(ids('').length, fixtures.length);
console.log('Remote search regression tests passed');
