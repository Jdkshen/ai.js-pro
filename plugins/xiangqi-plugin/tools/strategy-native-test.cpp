#include "../../../third-party/Pikafish/src/style_policy.h"
#include "../../../third-party/Pikafish/src/ucioption.h"
#include "../../../third-party/Pikafish/src/misc.h"
#include <cassert>
#include <sstream>
#include <iostream>
using namespace Stockfish;
// Single-threaded harness: only the diagnostic stream lock is replaced.
namespace Stockfish { std::ostream& operator<<(std::ostream& out, SyncCout) { return out; } }
int main() {
    std::vector<PlayStyle::Candidate> moves{{0,0,0,true,false}, {8,10,-2,true,false}, {4,-1,10,true,false}};
    assert(PlayStyle::select(0,moves,false,false)==0);
    assert(PlayStyle::select(1,moves,false,false)==1);
    assert(PlayStyle::select(2,moves,false,false)==2);
    assert(PlayStyle::select(1,moves,true,false)==0);
    assert(PlayStyle::select(2,moves,true,false)==0);
    moves[1].lossCp=13; assert(PlayStyle::select(1,moves,false,false)==0);
    moves[1].lossCp=8; moves[1].exact=false; assert(PlayStyle::select(1,moves,false,false)==0);
    moves[1].exact=true; moves[1].immediateDraw=true;
    assert(PlayStyle::select(1,moves,false,true)==0);
    moves[0].immediateDraw=true; assert(PlayStyle::select(1,moves,false,true)==1);
    assert(PlayStyle::select(1,{},false,true)==0);
    for(int round=0;round<3;++round) {
        OptionsMap options;
        options.add("Play Style",Option("Balanced var Balanced var Aggressive var Conservative","Balanced"));
        options.add("Contempt",Option(0,-200,200));
        for(auto name:{"Aggressive","Conservative","Balanced","Aggressive"}) {
            std::istringstream cmd(std::string("name Play Style value ")+name);
            options.setoption(cmd); assert(options["Play Style"]==name);
        }
        std::istringstream bad("name Play Style value Invalid"); options.setoption(bad);
        assert(options["Play Style"]=="Aggressive");
        std::ostringstream out; out<<options;
        assert(out.str().find("option name Play Style")!=std::string::npos);
        assert(out.str().find("option name Contempt")!=std::string::npos);
    }
    std::cout<<"PASS 31 native style/option checks\n";
}
