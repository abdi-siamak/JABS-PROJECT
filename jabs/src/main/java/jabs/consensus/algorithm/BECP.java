package jabs.consensus.algorithm;

import jabs.consensus.blockchain.LocalBlockTree; 
import jabs.ledgerdata.*;
import jabs.ledgerdata.becp.*;
import jabs.ledgerdata.becp.Process;
import jabs.network.message.GossipMessage;
import jabs.network.message.GossipMessageBuilder;
import jabs.network.node.nodes.becp.BECPNode;
import jabs.scenario.BECPScenario;
import jabs.simulator.Simulator;
import jabs.simulator.event.NodeCycleEvent;
import jabs.simulator.randengine.RandomnessEngine;

import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.util.*;
import java.util.stream.Collectors;

import com.google.common.collect.ArrayListMultimap;
import com.google.common.collect.Multimap;
/**
 * File: BECP.java
 * Description: Implements BECP system for JABS blockchain simulator.
 * Author: Siamak Abdi
 * Date: January 30, 2024
 */
public class BECP<B extends SingleParentBlock<B>, T extends Tx<T>> extends AbstractChainBasedConsensus<B, T>
        implements GossipBasedConsensus<B, T>, DeterministicFinalityConsensus<B, T> {
    
    //---------------------------------------------------------------------------------------------
    /**
     * BECP System Settings:
	/**
	 * Configuration for recommender parameters:
	 * For SSEP, REAP, REAP+, and ECP:
	 * - EPSILON_1 & EPSILON_2: 0.05
	 * - MIN_CONSECUTIVE_CYCLES_THRESHOLD: 5
	 * 
	 * For ARP:
	 * - EPSILON_1 & EPSILON_2: 0.5
	 * - MIN_CONSECUTIVE_CYCLES_THRESHOLD: 3
	 * 
	 * For Uniform latency:
	 * - REPUSH_TIMEOUT: 2
	 * - PULL_TIMEOUT: 1
	 * 
	 * For Pareto latency:
	 * - REPUSH_TIMEOUT: 9
	 * - PULL_TIMEOUT: 8
	 * 
	 * For EMP+:
	 * 
	 * 
	 * 
	 * 
	 */
	//----------Estimation Protocols---------------
    public static final boolean SSEP = Boolean.parseBoolean(System.getProperty("jabs.becp.ssep", "true")); // System Size Protocol (estimation protocol)
    public static final boolean REAP = false; // Robust Epidemic Aggregation Protocol (estimation and fail detection protocol) [Note: Still not functional for consensus]
    public static final boolean REAP_PLUS = Boolean.parseBoolean(System.getProperty("jabs.becp.reapPlus", "false")); // Robust Epidemic Aggregation Protocol-Plus
    public static final String RECOVERY_VERSION = "late-outcome-v1"; //******* */
	public static final boolean ARP = false; // Adaptive Restart Protocol (an adaptive restart mechanism for continuous epidemic systems)
    //----------Membership Protocols---------------
    public static final boolean NCP = true; // Node Cache Protocol
    public static final boolean EMP = false; // Expander Membership Protocol
    public static final boolean EMP_PLUS = false; // Expander Membership Protocol-Plus
    //----------Consensus Protocols----------------
    public static final boolean PTP = true; // Phase Transition Protocol (Information Dissemination consensus protocol)
	private static final boolean PROMPT_FINAL_VOTES = Boolean.parseBoolean(System.getProperty("jabs.becp.promptFinalVotes", "true"));
	public static final boolean PTP_VOTE_GATE = Boolean.parseBoolean(System.getProperty("jabs.becp.ptpVoteGate", "true"));
	public static final double FINAL_VOTE_WAIT_SECONDS = Double.parseDouble(System.getProperty("jabs.becp.finalVoteWaitSeconds", "0.0"));
	static {
		if (!Double.isFinite(FINAL_VOTE_WAIT_SECONDS) || FINAL_VOTE_WAIT_SECONDS < 0.0) {
			throw new IllegalArgumentException("Final-vote waiting time must be finite and non-negative.");
		}
		if (PTP_VOTE_GATE && FINAL_VOTE_WAIT_SECONDS > 0.0) {
			throw new IllegalArgumentException("Fixed-wait control requires jabs.becp.ptpVoteGate=false.");
		}
		if (!PTP_VOTE_GATE && !PROMPT_FINAL_VOTES) {
			throw new IllegalArgumentException("Immediate and fixed-wait voting require jabs.becp.promptFinalVotes=true.");
		}
	}

	public static String getFinalVoteReadinessMode() {
		if (PTP_VOTE_GATE) return "ptp";
		return FINAL_VOTE_WAIT_SECONDS > 0.0
				? "fixed-wait-" + Double.toString(FINAL_VOTE_WAIT_SECONDS)
				: "immediate";
	}
	public static final boolean ECP = false; // Epidemic Consensus Protocol (Data Aggregation consensus protocol)-Maximum number of blocks should be 1.
    //--------------------------------------------------------------------------------------------------
    public static final double EPSILON_1 = Double.parseDouble(System.getProperty("jabs.becp.epsilon", "0.05")); // (ECP, REAP, PTP, ARP) - Error value (epsilon) for estimation.
    public static final double EPSILON_2 = EPSILON_1; // (ECP, ARP) - Error value (epsilon) for estimation.
    public static final int MIN_CONSECUTIVE_CYCLES_THRESHOLD = Integer.parseInt(System.getProperty("jabs.becp.psi", "5")); // (ECP, REAP, PTP, ARP) - Minimum number of consecutive cycles threshold.
    static {
		if (!Double.isFinite(EPSILON_1) || EPSILON_1 <= 0.0 || EPSILON_1 >= 1.0) {
			throw new IllegalArgumentException("Convergence epsilon must be finite and strictly between 0 and 1.");
		}
		if (MIN_CONSECUTIVE_CYCLES_THRESHOLD < 1) {
			throw new IllegalArgumentException("Consecutive convergence cycles must be at least 1.");
		}
	}

	public static final int REPUSH_TIMEOUT = Integer.getInteger("jabs.becp.repushTimeoutCycles", 2);
	public static final int PULL_TIMEOUT = Integer.getInteger("jabs.becp.pullTimeoutCycles", 1);
	static {
		if (PULL_TIMEOUT < 1 || REPUSH_TIMEOUT <= PULL_TIMEOUT) {
			throw new IllegalArgumentException("Recovery timeouts require 1 <= Pull timeout < RePush timeout.");
		}
	}

	public static final int QUEUE_SIZE = 10; // (ECP, REAP, ARP)
    public static final int NUMBER_OF_PROCESSES = 5; // (ARP) - Number of processes working in parallel.
    public static final int WAIT_INFORM_TIME = 5; // (REAP+) Duration (in cycles) a node should wait before informing others with the corrected system size.
    public static final int HL = 2; // (EMP+) History cache item lifetime (number of cycles)
    private static final int H_MAX = 5; // (EMP+) Maximum number of hops in random walks
    private static final int R_MAX = 100; // (EMP+) Maximum reserve cache size
    //--------------------------------------------------------------------------------------------------
    private static final boolean WRITE_CONSENSUS_LOGS = true; // Write logs for the occurring consensus.
    private static final boolean RECORD_LEDGERS = true; // Record logs for the local ledgers.
    public static final boolean WRITE_SIMULATION_LOGS = false;
    //----------------------------------------------------------------------------------------------------------------------------
    private static PrintWriter writer;
    File directory = BECPScenario.directory;
    private double numOfParticipants; // stores the estimated system size.
    private GossipType gossipType = GossipType.PUSHING;
    private int aggregationCyclesECP; 
   	private int unchangedLeaderCyclesECP;
   	private int convergenceCyclesECP;
   	private int agreementCyclesECP;
   	private int lastTimeLeader = -1; //(ECP)
    private int aggregationCyclesARP; 
	private int consensusCyclesARP;
	private HashMap<BECPBlock, Integer> propagationCyclesPTP = new HashMap<>(); //(PTP protocol)
	private HashMap<BECPBlock, Integer> agreementCyclesPTP = new HashMap<>(); //(PTP protocol)
	private final Map<Integer, Double> finalVoteFirstSeenTimes = new HashMap<>();
	private int ConvergedCycles; // (REAP protocol)
	private HashSet<Integer> removedCachedBlocks = new HashSet<>();
    private Stack<ArrayList<BECPNode>> arrayListPool1 = new Stack<>(); //(NCP) for local neighbor cache.
    private Stack<HashMap<Integer, BECPBlock>> arrayListPool2 = new Stack<>(); //(PTP) for local block cache.
    private Stack<HashMap<Integer, Process>> arrayListPool3 = new Stack<>();//(ARP) for P.
    private Stack<Multimap<BECPNode, Integer>> arrayListPool4 = new Stack<>();//(EPM+) for main cache_s.
    private Stack<Multimap<BECPNode, Integer>> arrayListPool5 = new Stack<>();//(EPM+) for donated cache.
    private Stack<Multimap<BECPNode, Integer>> arrayListPool6 = new Stack<>();//(EPM+) for main cache_d.
    private Stack<ArrayList<BECPNode>> arrayListPool7 = new Stack<>();//(EPM) for neighborCache.
    public HashMap<Integer, Boolean> IMPs = new HashMap<>();//(EMP+) for recording IMPs.
    private LinkedHashMap<PushEntry, HashMap<BECPNode, ArrayList<BECPBlock>>> tempCrashedEvents_1 = new LinkedHashMap<>(); // (REAP+)
    private LinkedHashMap<RecoveryEntry, HashMap<BECPNode, ArrayList<BECPBlock>>> tempCrashedEvents_2 = new LinkedHashMap<>(); // (REAP+)
    HashMap<BECPBlock, BECPBlock> tempJoinedEvent = new HashMap<>(); // (REAP+)
    HashMap<BECPNode, Integer> WAIT_INFORM_TIMS = new HashMap<>(); // (REAP+)
    public static int count;
    
    public BECP(LocalBlockTree<B> localBlockTree) {
        super(localBlockTree);
        this.currentMainChainHead = localBlockTree.getGenesisBlock();
		// Directly constructed test nodes do not have a scenario log directory.
		if (directory == null) {
			return;
		}
        try {
            File file = new File(directory+"/events-log.txt");
            if (file.exists()) {
                file.delete();
            }
            writer = new PrintWriter(new FileWriter(file, true));
        } catch (Exception e) {
            e.printStackTrace();
        }
    }
    
    private enum GossipType {
        PUSHING,
        PULLING
    }

    public void newIncomingGossip(final Gossip gossip) {
        if (gossip instanceof BECPBlockGossip) {
        	LinkedHashSet<BECPBlock> updatedLedger = null;
        	HashMap<Integer, BECPBlock> senderBlockLocalCache;
        	HashMap<Integer, BECPBlock> peerBlockLocalCache;
        	HashMap<Integer, BECPBlock> copyBlockCache = null;
        	HashMap<Integer, Process> copiedP = null;
        	A copiedA = null;
        	C copiedC = null;
        	HashMap<Integer, Process> senderP;
        	ArrayList<BECPNode> copyNeighborCache = null;
        	ArrayList<BECPNode> senderNeighborCache = null;
        	Multimap<BECPNode, Integer> senderMainCache_s = null;
        	Multimap<BECPNode, Integer> donatedCache = null;
        	Multimap<BECPNode, Integer> mainCache_d = null;
        	Multimap<BECPNode, Integer> senderDonatedCache = null;
        	Multimap<BECPNode, Integer> senderMainCache_d = null;
        	ArrayList<BECPNode> peerNeighborCache = null;
        	BECPPull<B> senderPull;
        	BECPPush<B> senderPush;
        	BECPNode peer;
        	BECPNode sender;
        	BECPNode destination;
        	BECPBlockGossip<B> blockGossip;
        	double peerWeight = 0;
        	double peerValue = 0;
        	double senderWeight = 0;
        	double senderValue = 0;
        	double Cv;
        	ArrayList<BECPNode> EMPCache_1 = new ArrayList<>();
        	ArrayList<BECPNode> EMPCache_2 = new ArrayList<>();
        	Multimap<BECPNode, Integer> cache_1 = ArrayListMultimap.create();
        	Multimap<BECPNode, Integer> cache_2 = ArrayListMultimap.create();
        	boolean forward = false;
			boolean applyRecoveryPullMass = true;
    		
        	RandomnessEngine randomnessEngine = this.peerBlockchainNode.getNetwork().getRandom();
            sender = (BECPNode) gossip.getSender();
            blockGossip = (BECPBlockGossip<B>) gossip;
            peer = (BECPNode) this.peerBlockchainNode;

			if (REAP_PLUS && blockGossip.getRecoveryMembership() != null) {
				if (blockGossip.getRecoveryMembership().sender() != sender) {
					throw new IllegalStateException("Recovery membership evidence has the wrong sender.");
				}
				peer.mergeRecoveryMembership(blockGossip.getRecoveryMembership());
			}

            switch (blockGossip.getGossipType()){
                case PUSH:
                    senderPush = (BECPPush<B>) blockGossip;
                    if (true){
                        //*System.out.println("received a push from "+sender.getNodeID()+" in the node "+peer.getNodeID()+" at "+peer.getCycleNumber()); 
                        gossipType = GossipType.PULLING;
                        //****************Joining a Node*********************
                        if (REAP_PLUS) {
                        	   if(senderPush.isNewJoined()&&!peer.isCrashed) { // prevent sending the updates by a crashed node.
                               	updatedLedger = peer.getLocalLedger();
                               }
                               if(peer.isCrashed) { // prevent running a joined node before getting updates.
                               	break;
                               }
                        }
                        //****************Joining a Node*********************
                        //***** SSEP (System Size Estimation Protocol)*****//
                        if(SSEP){
                            peerValue = peer.getValue()/2;
                            peerWeight = peer.getWeight()/2;
                            peer.setValue(peerValue);
                            peer.setWeight(peerWeight);
                        }
                        //##### SSEP (System Size Estimation Protocol)#####//
                        //***** REAP (Robust Epidemic Aggregation Protocol)*****//
                        if (REAP) {
                        	Key key = new Key(senderPush.getSender().nodeID, senderPush.getCycleNumber());
                        	if(peer.getRecoveryCache().containsKey(key)) { // received a duplicate push message (detects a RePush).
                            	//*System.out.println("received a RePush from " +sender.getNodeID()+" in the node "+ peer.getNodeID()+" at "+peer.getSimulator().getSimulationTime());             
                        		peer.getRecoveryCache().remove(key);
                        		break;
                        	}
                       	 	peerValue = peer.getValue()/2;
                       	 	peerWeight = peer.getWeight()/2;
                       	 	peer.setValue(peerValue);
                       	 	peer.setWeight(peerWeight);
                        }
                        //##### REAP (Robust Epidemic Aggregation Protocol)#####//
                        //***** REAP_PLUS (Robust Epidemic Aggregation Protocol)*****//
						if (REAP_PLUS) {
							RecoveryExchangeId recoveryExchangeId = senderPush.getRecoveryExchangeId();
							if (senderPush.getCriticalPushFlag()) {
								if (recoveryExchangeId == null) {
									throw new IllegalStateException("Critical REAP+ Push has no recovery exchange ID.");
								}
								if (recoveryExchangeId.getSenderNodeId() != senderPush.getSender().getNodeID()) {
									throw new IllegalStateException(
											"Recovery exchange "
													+ recoveryExchangeId
													+ " does not match Push sender "
													+ senderPush.getSender().getNodeID()
													+ ".");
								}

								RecoveryEntry recoveryEntry = peer.getRecoveryExchangeCache().get(recoveryExchangeId);
								if (senderPush.isRecoveryRePush()) {
									if (recoveryEntry != null && !recoveryEntry.isRecoveryExchangeTerminal()) {
										int correction = recoveryEntry.resolveFromSender(senderPush.isReceivedPull());
										applyReceiverRecoveryCorrection(peer, recoveryEntry, correction);
										tempCrashedEvents_2.remove(recoveryEntry);
										recoveryEntry.clearReplicaState();
										peer.markRecoveryExchangeCompleted(recoveryExchangeId);
										peer.getRecoveryExchangeCache().remove(recoveryExchangeId);
									} else if (recoveryEntry == null && !senderPush.isReceivedPull()) {
										// An abort may arrive before its original Push.
										peer.markRecoveryExchangeCompleted(recoveryExchangeId);
									}

									break;
								}

								if (recoveryEntry != null || peer.isRecoveryExchangeCompleted(recoveryExchangeId)) {
									// Ignore a duplicate original Push.
									break;
								}
							}

							if (senderPush.getJoinedNodes() != null) {
								peer.getJoinedNodes().addAll(senderPush.getJoinedNodes());
							}

							peerValue = peer.getValue() / 2;
							peerWeight = peer.getWeight() / 2;
							peer.setValue(peerValue);
							peer.setWeight(peerWeight);
						}
                        //##### REAP_PLUS (Robust Epidemic Aggregation Protocol)#####//
                        //***** ARP (Adaptive Restart Protocol)*****//
                        if(ARP) {
                        	if(peer.getL()>senderPush.getL()) {break; };
                        	resolveEpoch(peer, peer.getCycleNumber(), blockGossip, randomnessEngine);
                        	for(Integer processID : peer.getP().keySet()) {
                        		Process process = peer.getP().get(processID);
                            	process.setValue(process.getValue()/2);
                            	process.setWeight(process.getWeight()/2);
                            }
                        	C c = peer.getC();
                			c.setValue(c.getValue()/2);
                			c.setWeight(c.getWeight()/2);
                            copiedP = getArrayListFromPool3();
                            copiedP = copyP(peer, copiedP);
                            copiedA = peer.getA().clone();
                            copiedC = peer.getC().clone();
                        }
                        //##### ARP (Adaptive Restart Protocol)#####//
                        //***** PTP (Phase Transition Protocol)*****//
                        if(PTP){
                            peerBlockLocalCache = peer.getBlockLocalCache();
                            for (BECPBlock becpBlock:peerBlockLocalCache.values()){
                                becpBlock.setVPropagation(becpBlock.getVPropagation()/2);
                                becpBlock.setWPropagation(becpBlock.getWPropagation()/2);
                                becpBlock.setVAgreement(becpBlock.getVAgreement()/2);
                                becpBlock.setWAgreement(becpBlock.getWAgreement()/2);
                            }
                            copyBlockCache = getArrayListFromPool2(); // send a copy of peerBlockLocalCache.
                            if(peerBlockLocalCache.size()>0){
                                for (BECPBlock peerBlock:peerBlockLocalCache.values()) {
                                    copyBlockCache.put(peerBlock.getHeight(), peerBlock.clone());
                                }
                            }
                        }
                        //##### PTP (Phase Transition Protocol)#####//
                        //***** ECP(Epidemic Consensus Protocol)*****//
                        if(ECP){
                        	peerBlockLocalCache = peer.getBlockLocalCache();
                        	Map.Entry<Integer, BECPBlock> entry = peer.getBlockLocalCache().entrySet().iterator().next();
                        	BECPBlock becpBlock = entry.getValue();
                        	becpBlock.setVDataAggregation(becpBlock.getVDataAggregation()/2);
                            becpBlock.setWDataAggregation(becpBlock.getWDataAggregation()/2);
                            becpBlock.setVDataConvergence(becpBlock.getVDataConvergence()/2);
                            becpBlock.setVDataAgreement(becpBlock.getVDataAgreement()/2);
                            becpBlock.setWeightValue(becpBlock.getWeightValue()/2);
                            becpBlock.setLeader(becpBlock.getLeader()); 
                            copyBlockCache = getArrayListFromPool2(); // send a copy of peerBlockLocalCache.
                            if(peerBlockLocalCache.size()>0){
                                for (BECPBlock peerBlock:peerBlockLocalCache.values()) {
                                    copyBlockCache.put(peerBlock.getHeight(), peerBlock.clone());
                                }
                            }
                        }
                        //##### ECP(Epidemic Consensus Protocol)#####//
                        //***** NCP (Node Cache Protocol)*****//
                        if(NCP){
                        	peerNeighborCache = peer.getNeighborsLocalCache();
                        	copyNeighborCache = getArrayListFromPool1();
                            copyNeighborCache.addAll(peerNeighborCache);
                            copyNeighborCache.remove(sender);
                        }
                        //##### NCP (Node Cache Protocol)#####//
                        if(EMP) {
                        	if(senderPush.getCycleNumber() + 1 < peer.getCycleNumber()) {
                        		//System.out.println("received a delayed Push"+"  h: "+ senderPush.getH());
                        		count++;
                        		//break;
                        	}
                        	senderNeighborCache = senderPush.getNeighborsLocalCache();
                        	//System.out.println(peer.getNeighborsLocalCache().size()+"  "+senderNeighborCache.size());
                        	int similarity = computeSimilarity(peer.getNeighborsLocalCache(), senderNeighborCache); //similarity: the number of common neighbors
                        	if ((similarity==0)||(senderPush.getH() > H_MAX)) {
                        		ArrayList<BECPNode> cache_m = new ArrayList<>();
                        		ArrayList<BECPNode> duplicates = new ArrayList<>();
                        		cache_m.clear();
                        		duplicates.clear();
                        		cache_m.addAll(peer.getNeighborsLocalCache());
                        		for(BECPNode neighbor:senderNeighborCache) {
                        			if (!cache_m.contains(neighbor)) {
                        		        cache_m.add(neighbor);
                        		    } else {
                        		        duplicates.add(neighbor);
                        		    }
                        		}
                        		
                        		while (cache_m.size() < (2 * BECPScenario.NEIGHBOR_CACHE_SIZE)) { // insert random entry into cache_m
                        	        /*
                        			BECPNode randomNode = (BECPNode) peer.getNetwork().getRandomNode();
                        	        if(cache_m.contains(randomNode)) {
                        	        	cache_m.add(randomNode); 
                        	        }
                        	        */
                        			for(BECPNode neighbor:duplicates) {
                        				cache_m.add(neighbor);
                        			}
                        			//System.out.println("stuck in the while loop");
                        		}
                        		//System.out.println("cache_m       "+ cache_m.size()); // cashe_m size is either 2qm or (2qm - 1).
                        		EMPCache_1.clear();
                        		EMPCache_2.clear();
                        		
                        		List<BECPNode> entries = new ArrayList<>(cache_m); 
                        		Collections.shuffle(entries, new Random(randomnessEngine.nextLong()));
                        		//********************************
                        		//EMPCache_1.add(sender);
                        		//********************************
                        		Iterator<BECPNode> iterator = entries.iterator();
                        		while(iterator.hasNext()) {
                        			BECPNode neighbor = iterator.next();
                        			if (neighbor==peer) { 
                        				EMPCache_2.add(neighbor);
                        				iterator.remove();
                         			} else if(neighbor==sender) { 
                         				EMPCache_1.add(neighbor);
                         				iterator.remove();
                         			}
                        		}
                        		//******************************** Splitting other entries
                        		for(BECPNode neighbor:entries) {
                        			if (EMPCache_1.size()<BECPScenario.NEIGHBOR_CACHE_SIZE) { 
                        				EMPCache_1.add(neighbor);
                         			} else if(EMPCache_2.size()<BECPScenario.NEIGHBOR_CACHE_SIZE) { 
                         				EMPCache_2.add(neighbor);
                         			}
                        		}
                        		//********************************
                                 //System.out.println("cache1       "+ EMPCache_1.size());
                                 //System.out.println("cache2       "+ EMPCache_2.size());
                                 //System.out.println("----------------------");
                        		 peer.getNeighborsLocalCache().clear();
                                 peer.getNeighborsLocalCache().addAll(EMPCache_1); // update local main cache
                                 copyNeighborCache = getArrayListFromPool7();
                                 copyNeighborCache.addAll(EMPCache_2); 
                                 forward = false; // to perform a Pull
                        	} else if (senderPush.getH() < H_MAX) {
                        		forward = true;
                        		if (similarity < senderPush.getV_d()) {
                        			senderPush.setD(peer);
                        			senderPush.setV_d(similarity);
                        		}
                        		destination = getForwardRandomNeighbor(peer, sender, randomnessEngine); //select random node else than [peer and sender] from main_cache
                        		senderPush.setH(senderPush.getH() + 1);
                        		peer.gossipMessage( 
                                        new GossipMessage(
                                        		new GossipMessageBuilder()
                                        		.setCycleNumber(senderPush.getCycleNumber())
                                        		.setValue(senderPush.getValue())
                                        		.setWeight(senderPush.getWeight())
                                        		.setBlockLocalCache(senderPush.getBlockLocalCache())
												.setCriticalPushFlag(senderPush.getCriticalPushFlag())
												.setIsReceivedPull(senderPush.isReceivedPull())
												.setRecoveryRePush(senderPush.isRecoveryRePush())
												.setCrashedNodes(senderPush.getCrashedNodes())
												.setJoinedNodes(senderPush.getJoinedNodes())
												.setIsNewJoined(senderPush.isNewJoined())
                                        		.setNeighborsLocalCache(senderPush.getNeighborsLocalCache())
                                        		.setD(senderPush.getD())
                                        		.setV_d(senderPush.getV_d())
                                        		.setH(senderPush.getH())
												.setRecoveryExchangeId(senderPush.getRecoveryExchangeId())
                                        		.setFinalConfirmationBitmaps(senderPush.getFinalConfirmationBitmaps())
												.buildPushGossip(sender, getSizeOfBlocks(senderPush.getBlockLocalCache()))
                                        ), destination);
                        	} else if (senderPush.getH() == H_MAX) {
                        		forward = true;
                        		if (similarity < senderPush.getV_d()) {
                        			senderPush.setD(peer);
                        			senderPush.setV_d(similarity);
                        		}
                        		senderPush.setH(senderPush.getH() + 1);
                        		destination = senderPush.getD();
                        		peer.gossipMessage( 
                                        new GossipMessage(
                                        		new GossipMessageBuilder()
                                        		.setCycleNumber(senderPush.getCycleNumber())
                                        		.setValue(senderPush.getValue())
                                        		.setWeight(senderPush.getWeight())
												.setBlockLocalCache(senderPush.getBlockLocalCache())
												.setCriticalPushFlag(senderPush.getCriticalPushFlag())
												.setIsReceivedPull(senderPush.isReceivedPull())
												.setRecoveryRePush(senderPush.isRecoveryRePush())
												.setCrashedNodes(senderPush.getCrashedNodes())
												.setJoinedNodes(senderPush.getJoinedNodes())
												.setIsNewJoined(senderPush.isNewJoined())
												.setNeighborsLocalCache(senderPush.getNeighborsLocalCache())
                                        		.setD(senderPush.getD())
                                        		.setV_d(senderPush.getV_d())
                                        		.setH(senderPush.getH())
                                        		.setRecoveryExchangeId(senderPush.getRecoveryExchangeId())
												.setFinalConfirmationBitmaps(senderPush.getFinalConfirmationBitmaps())
                                        		.buildPushGossip(sender, getSizeOfBlocks(senderPush.getBlockLocalCache()))
                                        ), destination);
                        	}
                        }
                        //***** EMP+ (Expander Membership Protocol)*****//
                        if(EMP_PLUS){
                        	if(senderPush.getCycleNumber()<peer.getCycleNumber()) {
                        		//System.out.println("received a delayed Push"+"  h: "+ senderPush.getH());
                        		//break;
                        	}
                        	IMPs.put(peer.getCycleNumber(), true);
                        	senderMainCache_s = senderPush.getMainCache_s();
                        	//System.out.println("1.two Q        "+ peer.getMainCache().size()+"  "+ senderMainCache_s.size()+" reserveCache  "+ peer.getReserveCache().size());
                        	int similarity = computeSimilarity(peer.getMainCache(), senderMainCache_s);
                        	int v = computeTotalCacheSize(peer.getMainCache(), senderMainCache_s, peer.getReserveCache()); 
                        	if (((v + 1) >= (2 * BECPScenario.NEIGHBOR_CACHE_SIZE)) || (senderPush.getH() > H_MAX)) {
                        		Multimap<BECPNode, Integer> cache_m = ArrayListMultimap.create();
                        		Multimap<BECPNode, Integer> duplicates = ArrayListMultimap.create();
                        		cache_m.clear();
                        		duplicates.clear();
                        		cache_m.putAll(peer.getMainCache());
                        		Iterator<Map.Entry<BECPNode, Integer>> iterator = senderMainCache_s.entries().iterator();
                        		while (iterator.hasNext()) {
                        		    Map.Entry<BECPNode, Integer> entry = iterator.next();
                        		    if (!cache_m.containsKey(entry.getKey())) {
                        		        cache_m.put(entry.getKey(), entry.getValue());
                        		    } else {
                        		        duplicates.put(entry.getKey(), entry.getValue());
                        		    }
                        		}
                        		//System.out.println("cache_m       "+ cache_m.size()+ ", duplicates       "+ duplicates.size());
                        		Iterator<Map.Entry<BECPNode, Integer>> iterator_1 = peer.getReserveCache().entries().iterator();
                        		while (((cache_m.size() + 1) < (2 * BECPScenario.NEIGHBOR_CACHE_SIZE)) && iterator_1.hasNext()) { // insert entry from reserved_cache into cache_m
                        		    Map.Entry<BECPNode, Integer> entry = iterator_1.next();
                        		    cache_m.put(entry.getKey(), entry.getValue());
                        		    iterator_1.remove(); 
                        		}
                        		Iterator <Map.Entry<BECPNode, Integer>> iterator_2 = duplicates.entries().iterator();   
                        		while ((cache_m.size() + 1) < (2 * BECPScenario.NEIGHBOR_CACHE_SIZE)) { // insert random entry into cache_m
                        	        /*
                        			BECPNode randomNode = (BECPNode) peer.getNetwork().getRandomNode();
                        	        if(cache_m.containsKey(randomNode)) {
                        	        	cache_m.put(randomNode, peer.getCycleNumber()); 
                        	        }
                        	        */
                        			
                        			if(iterator_2.hasNext()) {
                        	        	 Map.Entry<BECPNode, Integer> entry = iterator_2.next();      
                            	         cache_m.put(entry.getKey(), entry.getValue());               
                            	         iterator_2.remove();                                         
                        	         } else {
                        	        	System.out.println("stuck in a while loop to fill in cache_m");
                        	         }
                        	         
                        		}
                        		//System.out.println("cache_m       "+ cache_m.size()); // cashe_m size is either 2qm or (2qm - 1).
                        		cache_1.clear();
                        		cache_2.clear();
                        		
                        		List<Map.Entry<BECPNode, Integer>> entries = new ArrayList<>(cache_m.entries()); 
                        		Collections.shuffle(entries, new Random(randomnessEngine.nextLong()));
                        		//********************************
                        		cache_1.put(sender, peer.getCycleNumber()); // CHECK VALUE
                        		//********************************
                        		Iterator<Map.Entry<BECPNode, Integer>> iterator_3 = entries.iterator();
                        		while (iterator_3.hasNext()) {
                        			Map.Entry<BECPNode, Integer> entry = iterator_3.next();
                        			if (entry.getKey()==peer) { 
                         				cache_2.put(entry.getKey(), entry.getValue());
                         				iterator_3.remove();
                         			} else if(entry.getKey()==sender) { 
                         				cache_1.put(entry.getKey(), entry.getValue());
                         				iterator_3.remove();
                         			}
                        		}
                        		//******************************** Splitting other entries
                        		Iterator<Map.Entry<BECPNode, Integer>> iterator_4 = entries.iterator();
                        		while (iterator_4.hasNext()) {
                        			Map.Entry<BECPNode, Integer> entry = iterator_4.next();
                        			if (cache_1.size()<BECPScenario.NEIGHBOR_CACHE_SIZE) {
                         				cache_1.put(entry.getKey(), entry.getValue());
                         			} else if (cache_2.size()<BECPScenario.NEIGHBOR_CACHE_SIZE){
                         				cache_2.put(entry.getKey(), entry.getValue()); // CHECK VALUE
                         			}
                        		}
                        		//********************************
                                //System.out.println("cache1       "+ cache_1.size());
                                //System.out.println("cache2       "+ cache_2.size());
                                //System.out.println("----------------------");
                                peer.getMainCache().clear();
                                peer.getMainCache().putAll(cache_1); // update local main cache
                                Multimap<BECPNode, Integer> union = unionMultimap(peer, cache_2, peer.getHistoryCache()); // add the donated cache entries to the history cache
                                //union.removeAll(peer);
                                peer.getHistoryCache().clear(); 
                                peer.getHistoryCache().putAll(union);
                                
                                donatedCache = getArrayListFromPool5();
                                mainCache_d = getArrayListFromPool6();
                                mainCache_d.putAll(cache_1);
                                donatedCache.putAll(cache_2); 
                                forward = false; // to perform a Pull
                        	} else if (senderPush.getH() < H_MAX) {
                        		forward = true;
                        		if (similarity < senderPush.getV_d()) {
                        			senderPush.setD(peer);
                        			senderPush.setV_d(similarity);
                        		}
                        		destination = getForwardRandomNeighbor(peer, sender, peer.getMainCache(), randomnessEngine); //select random node else than [peer and sender] from main_cache
                        		senderPush.setH(senderPush.getH() + 1);
                        		peer.gossipMessage( 
                                        new GossipMessage(
                                        		new GossipMessageBuilder()
                                        		.setCycleNumber(senderPush.getCycleNumber())
                                        		.setValue(senderPush.getValue())
                                        		.setWeight(senderPush.getWeight())
												.setBlockLocalCache(senderPush.getBlockLocalCache())
												.setCriticalPushFlag(senderPush.getCriticalPushFlag())
												.setIsReceivedPull(senderPush.isReceivedPull())
												.setRecoveryRePush(senderPush.isRecoveryRePush())
												.setCrashedNodes(senderPush.getCrashedNodes())
												.setJoinedNodes(senderPush.getJoinedNodes())
												.setIsNewJoined(senderPush.isNewJoined())
												.setMainCache_S(senderMainCache_s)
                                        		.setD(senderPush.getD())
                                        		.setV_d(senderPush.getV_d())
                                        		.setH(senderPush.getH())
												.setRecoveryExchangeId(senderPush.getRecoveryExchangeId())
												.setFinalConfirmationBitmaps(senderPush.getFinalConfirmationBitmaps())
                                        		.buildPushGossip(sender, getSizeOfBlocks(senderPush.getBlockLocalCache()))
                                        ), destination);
                        		//*System.out.println("forwarded a message from "+sender.getNodeID()+" to "+ destination.getNodeID()+" by node "+peer.nodeID+" at "+ peer.getCycleNumber()); 
                        	} else if (senderPush.getH() == H_MAX) {
                        		forward = true;
                        		if (similarity < senderPush.getV_d()) {
                        			senderPush.setD(peer);
                        			senderPush.setV_d(similarity);
                        		}
                        		senderPush.setH(senderPush.getH() + 1);
                        		destination = senderPush.getD();
                        		peer.gossipMessage( 
                                        new GossipMessage(
                                        		new GossipMessageBuilder()
                                        		.setCycleNumber(senderPush.getCycleNumber())
                                        		.setValue(senderPush.getValue())
                                        		.setWeight(senderPush.getWeight())
												.setBlockLocalCache(senderPush.getBlockLocalCache())
												.setCriticalPushFlag(senderPush.getCriticalPushFlag())
												.setIsReceivedPull(senderPush.isReceivedPull())
												.setRecoveryRePush(senderPush.isRecoveryRePush())
												.setCrashedNodes(senderPush.getCrashedNodes())
												.setJoinedNodes(senderPush.getJoinedNodes())
												.setIsNewJoined(senderPush.isNewJoined())
												.setMainCache_S(senderMainCache_s)
                                        		.setD(senderPush.getD())
                                        		.setV_d(senderPush.getV_d())
                                        		.setH(senderPush.getH())
												.setRecoveryExchangeId(senderPush.getRecoveryExchangeId())
												.setFinalConfirmationBitmaps(senderPush.getFinalConfirmationBitmaps())
                                        		.buildPushGossip(sender, getSizeOfBlocks(senderPush.getBlockLocalCache()))
                                        ), destination);
                        		//*System.out.println("Lastly, forwarded a message from "+sender.getNodeID()+" to "+ destination.getNodeID()+" by node "+peer.nodeID+" at "+ peer.getCycleNumber()); 
                        	}
                        }
                        //##### EMP+ (Expander Membership Protocol)#####//
                        //***** Perform PULL *****//
                        if (!forward) {
                            performPull(peer, sender, peerValue, peerWeight, copyNeighborCache, copyBlockCache, updatedLedger, peer, donatedCache, mainCache_d, senderPush.getRecoveryExchangeId());
                        }
                        //##### Perform PULL #####//
                        //*System.out.println("sent a pull from "+peer.getNodeID()+" to "+ sender.getNodeID()+" at "+ peer.getSimulator().getSimulationTime()); 
                        //***** SSEP (System Size Estimation Protocol)*****//
                        if(SSEP){
                            senderValue = senderPush.getValue();
                            senderWeight = senderPush.getWeight();
                            peer.setValue(peerValue + senderValue);
                            peer.setWeight(peerWeight + senderWeight);
                        }
                        //##### SSEP (System Size Estimation Protocol)#####//
                        //***** REAP (Robust Epidemic Aggregation Protocol)*****//
                        if(REAP){
                      	 	senderValue = senderPush.getValue();
                       	 	senderWeight = senderPush.getWeight();
                        	peer.setValue(peerValue + senderValue); // update aggregation pair.
                            peer.setWeight(peerWeight + senderWeight);
                            //-----------------------------------------------
                        	ArrayList<Double> estimates = new ArrayList<>(); // the enqueue of estimates.
                            estimates.add(peerValue/peerWeight);
                            estimates.add(senderValue/senderWeight);
                            if(peer.getReapQueue().size() == QUEUE_SIZE){ // if the queue is full.
                                peer.getReapQueue().poll();
                                peer.getReapQueue().add(estimates);
                            }else{
                                peer.getReapQueue().add(estimates);
                            }
                            //-----------------------------------------------
                            if(senderPush.getCriticalPushFlag()){ // replicate critical pairs (v, w, [vp, wp, va, wa]).
                            	//System.out.println("node " + sender.getNodeID()+" with cycle "+senderPush.getCycleNumber()+" recorded in "+ peer.getNodeID());
                            	Key key = new Key(senderPush.getSender().nodeID, senderPush.getCycleNumber());
                            	HashMap<Integer, ReplicaBlock> replicaBlockCache = new HashMap<>();
								peer.getRecoveryCache().put(key, new RecoveryEntry(senderPush.getSender(), peer.getCycleNumber(), REPUSH_TIMEOUT, peer.getValue(), peer.getWeight(), replicaBlockCache));
				                //System.out.println("Recovery cache size is "+peer.getRecoveryCache().size()+ " for node "+ peer.getNodeID()+" at "+peer.getSimulator().getSimulationTime());
                            }
                            //-----------------------------------------------
                            Cv = coefficientOfVariance(peer.getReapQueue());
                            if(Cv <= EPSILON_1){
                                ConvergedCycles++;
                                if(ConvergedCycles == MIN_CONSECUTIVE_CYCLES_THRESHOLD){ // detect convergence.
                                    peer.setConvergenceFlag(true);
                                    ConvergedCycles = 0;
                                }
                            }else{
                                ConvergedCycles = 0; // reset the counter.
                            }
                        }
                        //##### REAP (Robust Epidemic Aggregation Protocol)#####//
                        //***** REAP_PLUS (Robust Epidemic Aggregation Protocol)*****//
                        if(REAP_PLUS){
                      	 	senderValue = senderPush.getValue();
                       	 	senderWeight = senderPush.getWeight();
                        	peer.setValue(peerValue + senderValue); 
                            peer.setWeight(peerWeight + senderWeight);
                            if(senderPush.getCriticalPushFlag()){ // replicate critical pairs (v, w, [vp, wp, va, wa]).
                            	//System.out.println("node " + sender.getNodeID()+" with cycle "+senderPush.getCycleNumber()+" recorded in "+ peer.getNodeID());
                            	RecoveryExchangeId recoveryExchangeId = senderPush.getRecoveryExchangeId();
								if (recoveryExchangeId == null) {
									throw new IllegalStateException("Critical REAP+ Push has no recovery exchange ID.");
								}
                            	//-------------------------------------------------------------------
								HashMap<Integer, ReplicaBlock> replicaBlockCache = new HashMap<>();
								peerBlockLocalCache = peer.getBlockLocalCache();
								if (peerBlockLocalCache.size() > 0) {
									for (BECPBlock peerBlock : peerBlockLocalCache.values()) {
										ReplicaBlock replicaBlock = new ReplicaBlock();
										replicaBlock.setVPropagation(peerBlock.getVPropagation());
										replicaBlock.setWPropagation(peerBlock.getWPropagation());
										replicaBlock.setVAgreement(peerBlock.getVAgreement());
										replicaBlock.setWAgreement(peerBlock.getWAgreement());
										replicaBlock.setBlockCreator(peerBlock.getCreator());
										replicaBlock.setBlockHash(peerBlock.getHash());
										replicaBlockCache.put(peerBlock.getHeight(), replicaBlock);
									}
								}
								/*
								* Store the PTP mass received in the sender's Push
								* separately from this receiver's Pull mass.
								*/
								HashMap<Integer, ReplicaBlock> incomingPushBlockCache = new HashMap<>();
								HashMap<Integer, BECPBlock> incomingBlockLocalCache = senderPush.getBlockLocalCache();
								if (incomingBlockLocalCache != null) {
									for (BECPBlock incomingBlock : incomingBlockLocalCache.values()) {
										ReplicaBlock incomingReplicaBlock = new ReplicaBlock();
										incomingReplicaBlock.setVPropagation(incomingBlock.getVPropagation());
										incomingReplicaBlock.setWPropagation(incomingBlock.getWPropagation());
										incomingReplicaBlock.setVAgreement(incomingBlock.getVAgreement());
										incomingReplicaBlock.setWAgreement(incomingBlock.getWAgreement());
										incomingReplicaBlock.setBlockCreator(incomingBlock.getCreator());
										incomingReplicaBlock.setBlockHash(incomingBlock.getHash());
										incomingPushBlockCache.put(incomingBlock.getHeight(), incomingReplicaBlock);
									}
								}
								peer.getRecoveryExchangeCache().put(
										recoveryExchangeId,
										new RecoveryEntry(
												senderPush.getSender(),
												peer.getCycleNumber(),
												REPUSH_TIMEOUT,
												peerValue,
												peerWeight,
												senderPush.getValue(),
												senderPush.getWeight(),
												replicaBlockCache,
												incomingPushBlockCache));
                            	//System.out.println("Recovery cache size is "+peer.getRecoveryCache().size()+ " for node "+ peer.getNodeID()+" at "+peer.getSimulator().getSimulationTime());
                            }
                        }
                        //##### REAP_PLUS (Robust Epidemic Aggregation Protocol)#####//
                        //***** ARP (Adaptive Restart Protocol)*****//
                        if(ARP) {
                        	senderP = senderPush.getP();
                        	if (senderPush.getL() == peer.getL()) { // Update local tuples in all processes
                        	    for (Integer pEntry : peer.getP().keySet()) {
                        	    	if (peer.getP().get(pEntry).getIdentifier() == senderP.get(pEntry).getIdentifier()) { // compares same process IDs.
                    	                double oldValue = peer.getP().get(pEntry).getValue();
                    	                double oldWeight = peer.getP().get(pEntry).getWeight();
                    	                peer.getP().get(pEntry).setValue(oldValue + senderP.get(pEntry).getValue());
                    	                peer.getP().get(pEntry).setWeight(oldWeight + senderP.get(pEntry).getWeight());
                    	            }
                        	    }
                        	    if(peer.getC().getIdentifier()== senderPush.getC().getIdentifier()) {
                        	    	C c = peer.getC();
                        			c.setValue(c.getValue()+senderPush.getC().getValue());
                        			c.setWeight(c.getWeight()+senderPush.getC().getWeight());
                        	    }
                        	}
                        }
                        //##### ARP (Adaptive Restart Protocol)#####//
                        //***** NCP (Node Cache Protocol)*****//
                        if(NCP){
                            senderNeighborCache = senderPush.getNeighborsLocalCache();
                            peerNeighborCache = union(peerNeighborCache, senderNeighborCache);
                            peerNeighborCache = union(peerNeighborCache, sender);
                            trimCache(peer.getNeighborsLocalCache().size(), peerNeighborCache, this.peerBlockchainNode.getNetwork().getRandom());
                            peer.setNeighborsLocalCache(peerNeighborCache);
                        }
                        //##### NCP (Node Cache Protocol)#####//
                        //***** PTP (Phase Transition Protocol)*****//
                        if(PTP){
                            senderBlockLocalCache = senderPush.getBlockLocalCache();
                            for(BECPBlock blockSender:senderBlockLocalCache.values()){
                            	if(!tempJoinedEvent.containsKey(blockSender)&&blockSender.getCycleNumber()<=peer.getJoinCycle()) { // check only for rejoined nodes
                            		tempJoinedEvent.put(blockSender, blockSender);
                            	}
                            	resolveDuplication(blockSender, peer);
                            }
							for (BECPConfirmationBitmap confirmationBitmap : senderPush.getFinalConfirmationBitmaps()) {
								BECPBlock incomingBlock = senderBlockLocalCache.get(confirmationBitmap.getHeight());
								if (incomingBlock != null && incomingBlock.getHash() == confirmationBitmap.getBlockHash()) {
									peer.mergeFinalConfirmationBitmap(incomingBlock, confirmationBitmap);
									learnQuorumCandidate(incomingBlock, peer);
								}
							}
                        }
                        //##### PTP (Phase Transition Protocol)#####//
                        //***** ECP (Epidemic Consensus Protocol)*****//
                        if(ECP) {
                        	 senderBlockLocalCache = senderPush.getBlockLocalCache();
                        	 Map.Entry<Integer, BECPBlock> senderEntry = senderBlockLocalCache.entrySet().iterator().next();
                         	 BECPBlock senderBlock = senderEntry.getValue();
                         	 Map.Entry<Integer, BECPBlock> entry = peer.getBlockLocalCache().entrySet().iterator().next();
                        	 BECPBlock becpBlock = entry.getValue();
                         	 
                         	 ArrayList<Double> estimates = new ArrayList<>(); // the enqueue of estimates.
                             estimates.add(becpBlock.getVDataAggregation()/becpBlock.getWDataAggregation());
                             estimates.add(senderBlock.getVDataAggregation()/senderBlock.getWDataAggregation());
                             if(peer.getECPQueue().size() == QUEUE_SIZE){ // if the queue is full.
                                 peer.getECPQueue().poll();
                                 peer.getECPQueue().add(estimates);
                             }else{
                                 peer.getECPQueue().add(estimates);
                             }
                         	 becpBlock.setVDataAggregation(becpBlock.getVDataAggregation()+senderBlock.getVDataAggregation());
                         	 becpBlock.setWDataAggregation(becpBlock.getWDataAggregation()+senderBlock.getWDataAggregation());
                         	 becpBlock.setVDataConvergence(becpBlock.getVDataConvergence()+senderBlock.getVDataConvergence());
                         	 becpBlock.setVDataAgreement(becpBlock.getVDataAgreement()+senderBlock.getVDataAgreement());
                         	 becpBlock.setWeightValue(becpBlock.getWeightValue()+senderBlock.getWeightValue());
                         	 becpBlock.setLeader(Math.max(becpBlock.getLeader(), senderBlock.getLeader()));
                        }
                        //***** ECP (Epidemic Consensus Protocol)*****//
                        if(NCP) {
                        	releaseArrayListToPool1(senderNeighborCache);
                        }
                        if(PTP||ECP) {
                        	releaseArrayListToPool2(senderBlockLocalCache);
                        }
                        if(ARP) {
                        	releaseArrayListToPool3(senderP);
                        }
                        if(EMP_PLUS) {
                        	//releaseArrayListToPool4(senderMainCache_s);
                        }
                        if (EMP) {
                        	//releaseArrayListToPool7(peerNeighborCache);
                        }
                    }
                    break;
				case FINAL_CONFIRMATION:
					BECPFinalConfirmation finalConfirmation = (BECPFinalConfirmation) blockGossip;
					int confirmationHeight = finalConfirmation.getHeight();
					BECPBlock confirmationBlock = finalConfirmation.getBlock();
					int confirmerNodeId = finalConfirmation.getConfirmerNodeId();
					MembershipSnapshot confirmationSnapshot = peer.getOrCreateMembershipSnapshot(confirmationHeight);

					// The message must refer to this height's fixed sigma_h.
					if (!confirmationSnapshot.getSnapshotId().equals(finalConfirmation.getSnapshotId())) {
						break;
					}

					// The block carried by the confirmation must match h.
					if (confirmationBlock == null || confirmationBlock.getHeight() != confirmationHeight) {
						break;
					}

					// The claimed confirmer must match the original gossip sender.
					if (finalConfirmation.getSender().getNodeID() != confirmerNodeId) {
						break;
					}

					// Only members of M_h may contribute to q_h.
					if (!confirmationSnapshot.containsMember(confirmerNodeId)) {
						break;
					}

					peer.recordFinalConfirmation(confirmationHeight, confirmationBlock, confirmerNodeId);
					learnQuorumCandidate(confirmationBlock, peer);
					break;
				
                case PULL:
                    senderPull = (BECPPull<B>) blockGossip;
                    if (true) {
                		//*System.out.println("received a pull from "+sender.getNodeID()+" in the node "+peer.getNodeID()+" at "+peer.getSimulator().getSimulationTime());
                    	//***** SSEP (System Size Estimation Protocol)*****//
                        if (SSEP) {
                            peerValue = peer.getValue();
                            peerWeight = peer.getWeight();
                            senderValue = senderPull.getValue();
                            senderWeight = senderPull.getWeight();
                            peer.setValue(peerValue + senderValue);
                            peer.setWeight(peerWeight + senderWeight);
                        }
                        //##### SSEP (System Size Estimation Protocol)#####//
                        //***** REAP (Robust Epidemic Aggregation Protocol)*****//
                        if(REAP){
                            peerValue = peer.getValue();
                            peerWeight = peer.getWeight();
                            senderValue = senderPull.getValue();
                            senderWeight = senderPull.getWeight();
                            peer.setValue(peerValue + senderValue);
                            peer.setWeight(peerWeight + senderWeight);
                            //-----------------------------------------------
                            ArrayList<Double> estimates = new ArrayList<>();
                            estimates.add(peerValue/peerWeight);
                            estimates.add(senderValue/senderWeight);
                            if(peer.getReapQueue().size() == QUEUE_SIZE){
                                peer.getReapQueue().poll();
                                peer.getReapQueue().add(estimates);
                            }else{
                                peer.getReapQueue().add(estimates);
                            }
                            Cv = coefficientOfVariance(peer.getReapQueue());
                            if(Cv <= EPSILON_1){
                                ConvergedCycles++;
                                if(ConvergedCycles == MIN_CONSECUTIVE_CYCLES_THRESHOLD){ // detect convergence.
                                    peer.setConvergenceFlag(true);
                                    ConvergedCycles = 0;
                                }
                            }else{
                                ConvergedCycles = 0; // reset the counter.
                            }
                        }
                        //##### REAP (Robust Epidemic Aggregation Protocol)#####//
                        //***** REAP_PLUS (Robust Epidemic Aggregation Protocol)*****//
                        if(REAP_PLUS){
							RecoveryExchangeId receivedExchangeId = senderPull.getRecoveryExchangeId();
							PushEntry matchedPushEntry = null;
							applyRecoveryPullMass = true;
							/*
							* A normal REAP+ Pull that belongs to a recovery exchange
							* may affect mass only while that exact exchange is PENDING.
							*/
							if (receivedExchangeId != null) {
								if (receivedExchangeId.getSenderNodeId() != peer.getNodeID()) {
									throw new IllegalStateException(
											"Received Pull contains recovery exchange "
											+ receivedExchangeId
											+ " but node "
											+ peer.getNodeID()
											+ " is not the exchange origin.");
								}

								for (PushEntry pushEntry : peer.getPushEntriesBuffer()) {
									RecoveryExchangeId pendingExchangeId = pushEntry.getRecoveryExchangeId();
									if (pendingExchangeId == null) {
										continue;
									}
									if (!pendingExchangeId.equals(receivedExchangeId)) {
										continue;
									}

									if (pushEntry.getDestination().getNodeID()!= senderPull.getSender().getNodeID()) {
										throw new IllegalStateException(
												"Recovery Pull for exchange "
												+ receivedExchangeId
												+ " came from unexpected node "
												+ senderPull.getSender().getNodeID()
												+ ".");
									}

									matchedPushEntry = pushEntry;
									break;
								}

								/*
								* No live record means this is a delayed/duplicate Pull
								* for an exchange that has already been completed/removed.
								*/
								if (matchedPushEntry == null) {
									applyRecoveryPullMass = false;
								} else if (
										matchedPushEntry.isRecoveryExchangeTerminal()) {
									/*
									* MERGED  -> duplicate Pull
									* RESTORED -> late Pull after sender restoration
									*
									* Neither may apply mass again.
									*/
									applyRecoveryPullMass = false;
								} else {
									boolean merged = matchedPushEntry.transitionRecoveryExchangeState(RecoveryExchangeState.MERGED);
									if (merged) {
										matchedPushEntry.setReceivedPull(true);
									} else {
										applyRecoveryPullMass = false;
									}
								}
							}
                        	if(peer.isCrashed) {
                        		//System.out.println("node "+peer.nodeID+" received updates from " +sender.nodeID);
                    			peer.isCrashed = false;
                    			agreementCyclesPTP.clear();
                    			propagationCyclesPTP.clear();
								finalVoteFirstSeenTimes.clear();
                    			tempCrashedEvents_1.clear();
                    			tempCrashedEvents_2.clear();
								mergeRecoveredLedger(peer, senderPull.getLocalLedger());
								peer.setCurrentPreferredBlock(peer.getLastConfirmedBlock());
                        		peer.setCycleNumber(senderPull.getCycleNumber());
                        		peer.setJoinCycle(senderPull.getCycleNumber());
                        		//System.out.println("the updated cycle is "+ peer.getCycleNumber());
                        		for (BECPBlock cashBlock:senderPull.getBlockLocalCache().values()) {
                        			boolean addToCash = true;
                        			for (BECPBlock commitBlock:peer.getLocalLedger()) {
                        				if (cashBlock.getHeight()==commitBlock.getHeight()) {
                        					addToCash = false;
                        					break;
                            			}
                        			}
                        			if(addToCash) {
                        				tempJoinedEvent.put(cashBlock, cashBlock);
                        				//System.out.println(cashBlock.getHeight()+" "+cashBlock.getCycleNumber()+" "+ cashBlock.getState());
                        			}
                            	}
                             //****************Joining a Node*********************
                    		}else if (applyRecoveryPullMass) {
                    			peerValue = peer.getValue();
                                peerWeight = peer.getWeight();
                                senderValue = senderPull.getValue();
                                senderWeight = senderPull.getWeight();
                                peer.setValue(peerValue + senderValue);
                                peer.setWeight(peerWeight + senderWeight);
                    		}
							if (senderPull.getJoinedNodes() != null) {
								peer.getJoinedNodes().addAll(senderPull.getJoinedNodes());
							}
                        }
                        //##### REAP_PLUS (Robust Epidemic Aggregation Protocol)#####//
                        //***** ARP (Adaptive Restart Protocol)*****//
                        if(ARP) {
                        	senderP = senderPull.getP();
                            resolveEpoch(peer, peer.getCycleNumber(), blockGossip, randomnessEngine);
                            if (senderPull.getL() == peer.getL()) { // Update local tuples in all processes
                                for (Integer pEntry : peer.getP().keySet()) {
                                	if (peer.getP().get(pEntry).getIdentifier() == senderP.get(pEntry).getIdentifier()) { // compares same process IDs.
                                        double oldValue = peer.getP().get(pEntry).getValue();
                                        double oldWeight = peer.getP().get(pEntry).getWeight();
                                        peer.getP().get(pEntry).setValue(oldValue + senderP.get(pEntry).getValue());
                                        peer.getP().get(pEntry).setWeight(oldWeight + senderP.get(pEntry).getWeight());
                                    }
                                }
                                if(peer.getC().getIdentifier()== senderPull.getC().getIdentifier()) {
                        	    	C c = peer.getC();
                        			c.setValue(c.getValue()+senderPull.getC().getValue());
                        			c.setWeight(c.getWeight()+senderPull.getC().getWeight());
                        	    }
                            }
                        }
                        //##### ARP (Adaptive Restart Protocol)#####//
                        //***** NCP (Node Cache Protocol)*****//
                        if (NCP) {
                            peerNeighborCache = peer.getNeighborsLocalCache();
                            senderNeighborCache = senderPull.getNeighborsLocalCache();
                            peerNeighborCache = union(peerNeighborCache, senderNeighborCache);
                            peerNeighborCache = union(peerNeighborCache, sender);
                            trimCache(peer.getNeighborsLocalCache().size(), peerNeighborCache, this.peerBlockchainNode.getNetwork().getRandom());
                            peer.setNeighborsLocalCache(peerNeighborCache);
                        }
                        //##### NCP (Node Cache Protocol)#####//
                        if (EMP) {
                        	if(senderPull.getCycleNumber()<peer.getCycleNumber()) {
                        		//System.out.println("received a delayed Pull");
                        		//break;
                        	}
                        	senderNeighborCache = senderPull.getNeighborsLocalCache();
                        	peer.getNeighborsLocalCache().clear();
                    		peer.getNeighborsLocalCache().addAll(senderNeighborCache); // Update local main cache
                        }
                        //***** EMP+ (Expander Membership Protocol)*****//
                        if (EMP_PLUS) {
                        	if(senderPull.getCycleNumber()<peer.getCycleNumber()) {
                        		//System.out.println("received a delayed Pull");
                        		//break;
                        	}
                        	senderDonatedCache = senderPull.getDonatedCache();
                        	senderMainCache_d = senderPull.getMainCache_d();
                        	if(IMPs.get(peer.getCycleNumber())==false){
                        		peer.getMainCache().clear();
                        		peer.getMainCache().putAll(senderDonatedCache); // Update local main cache
                        	}else {
                        		IMP(peer, senderPull, randomnessEngine); // call Interleave Management Procedure
                        	}
                        	while (peer.getReserveCache().size() > R_MAX) { // remove the oldest entry
                        		long currentTime = peer.getCycleNumber();
                        	    Map.Entry<BECPNode, Integer> oldestEntry = peer.getReserveCache()
                        	            .entries()
                        	            .stream()
                        	            .max((e1, e2) -> Long.compare(
                        	                currentTime - e1.getValue(), 
                        	                currentTime - e2.getValue())
                        	            ) 
                        	            .orElse(null);
                        		
                        		if (oldestEntry != null) {
                        		    peer.getReserveCache().remove(oldestEntry.getKey(),  oldestEntry.getValue());
                        		}
                        	}
                        }
                        //##### EMP+ (Expander Membership Protocol)#####//
                        //***** PTP (Phase Transition Protocol)*****//
                        if (PTP) {
                            senderBlockLocalCache = senderPull.getBlockLocalCache();
    						/*
							* A duplicate or delayed REAP+ Pull must not apply
							* its block-specific PTP mass again.
							*
							* For non-REAP+ operation, PTP behavior is unchanged.
							*/
							if (applyRecoveryPullMass) {
								for (BECPBlock blockSender : senderBlockLocalCache.values()) {
									if (!tempJoinedEvent.containsKey(blockSender) && blockSender.getCycleNumber() <= peer.getJoinCycle()) {
										tempJoinedEvent.put(blockSender, blockSender);
									}

									resolveDuplication(blockSender, peer);
								}
							}
							for (BECPConfirmationBitmap confirmationBitmap : senderPull.getFinalConfirmationBitmaps()) {
								BECPBlock incomingBlock = senderBlockLocalCache.get(confirmationBitmap.getHeight());
								if (incomingBlock != null && incomingBlock.getHash() == confirmationBitmap.getBlockHash()) {
									peer.mergeFinalConfirmationBitmap(incomingBlock, confirmationBitmap);
									learnQuorumCandidate(incomingBlock, peer);
								}
							}
                        }
                        //##### PTP (Phase Transition Protocol)#####//
                        //***** ECP (Epidemic Consensus Protocol)*****//
                        if (ECP) {
                        	 senderBlockLocalCache = senderPull.getBlockLocalCache();
                        	 Map.Entry<Integer, BECPBlock> senderEntry = senderBlockLocalCache.entrySet().iterator().next();
                         	 BECPBlock senderBlock = senderEntry.getValue();
                        	 Map.Entry<Integer, BECPBlock> peerEntry = peer.getBlockLocalCache().entrySet().iterator().next();
                         	 BECPBlock becpBlock = peerEntry.getValue();
                         	 
                             ArrayList<Double> estimates = new ArrayList<>(); // the enqueue of estimates.
                             estimates.add(becpBlock.getVDataAggregation()/becpBlock.getWDataAggregation());
                             estimates.add(senderBlock.getVDataAggregation()/senderBlock.getWDataAggregation());
                             if(peer.getECPQueue().size() == QUEUE_SIZE){ // if the queue is full.
                                 peer.getECPQueue().poll();
                                 peer.getECPQueue().add(estimates);
                             }else{
                                 peer.getECPQueue().add(estimates);
                             }
                             becpBlock.setVDataAggregation(becpBlock.getVDataAggregation()+senderBlock.getVDataAggregation());
                             becpBlock.setWDataAggregation(becpBlock.getWDataAggregation()+senderBlock.getWDataAggregation());
                             becpBlock.setVDataConvergence(becpBlock.getVDataConvergence()+senderBlock.getVDataConvergence());
                             becpBlock.setVDataAgreement(becpBlock.getVDataAgreement()+senderBlock.getVDataAgreement());
                             becpBlock.setWeightValue(becpBlock.getWeightValue()+senderBlock.getWeightValue());
                             becpBlock.setLeader(Math.max(becpBlock.getLeader(), senderBlock.getLeader()));
                        }
                        //***** ECP (Epidemic Consensus Protocol)*****//
                        if(NCP) {
                            releaseArrayListToPool1(senderNeighborCache);
                        }
                        if(PTP||ECP) {
                        	releaseArrayListToPool2(senderBlockLocalCache);
                        }
                        if(ARP) {
                        	releaseArrayListToPool3(senderP);
                        }
                        if(EMP_PLUS) {
                        	//releaseArrayListToPool5(senderDonatedCache);
                        	//releaseArrayListToPool6(senderMainCache_d);
                        }
                        if (EMP) {
                        	//releaseArrayListToPool7(peerNeighborCache);
                        }
                    }
                    break;
            }
			if (PTP) advanceReadyFinalConfirmations(peer);
        }
    }

	private static void applyReceiverRecoveryCorrection(BECPNode peer, RecoveryEntry entry, int direction) {
		if (direction == 0) {
			return;
		}
		peer.setValue(peer.getValue() + direction * (entry.getReplicaValue() - entry.getIncomingPushValue()));
		peer.setWeight(peer.getWeight() + direction * (entry.getReplicaWeight() - entry.getIncomingPushWeight()));
		Set<Integer> heights = new HashSet<>(entry.getReplicaBlockCache().keySet());
		heights.addAll(entry.getIncomingPushBlockCache().keySet());
		for (Integer height : heights) {
			BECPBlock block = peer.getBlockLocalCache().get(height);
			if (block == null) {
				continue;
			}
			ReplicaBlock pull = entry.getReplicaBlockCache().get(height);
			ReplicaBlock push = entry.getIncomingPushBlockCache().get(height);

			double vp = 0.0;
			double wp = 0.0;
			double va = 0.0;
			double wa = 0.0;

			if (pull != null && pull.getBlockHash() == block.getHash()) {
				vp += pull.getVPropagation();
				wp += pull.getWPropagation();
				va += pull.getVAgreement();
				wa += pull.getWAgreement();
			}

			if (push != null && push.getBlockHash() == block.getHash()) {
				vp -= push.getVPropagation();
				wp -= push.getWPropagation();
				va -= push.getVAgreement();
				wa -= push.getWAgreement();
			}

			block.setVPropagation(block.getVPropagation() + direction * vp);
			block.setWPropagation(block.getWPropagation() + direction * wp);
			block.setVAgreement(block.getVAgreement() + direction * va);
			block.setWAgreement(block.getWAgreement() + direction * wa);
		}
	}

	public void newCycle(final BECPNode peer){
		HashMap<Integer, BECPBlock> peerBlockLocalCache = peer.getBlockLocalCache();
		HashMap<Integer, BECPBlock>  copyBlockCache = null;
    	HashMap<Integer, Process> copiedP = null;
    	A copiedA = null;
    	C copiedC = null;
    	ArrayList<BECPNode> copyNeighborCache = null;
    	Multimap<BECPNode, Integer> copyMainCache_s = null;
    	BECPNode destination = null;
    	double wAgreement;
    	double vAgreement;
    	double wPropagation;
    	double vPropagation;
    	double peerWeight = 0;
    	double peerValue = 0;
    	Simulator simulator = this.peerBlockchainNode.getSimulator();
    	RandomnessEngine randomnessEngine = this.peerBlockchainNode.getNetwork().getRandom();
    	double currentTime = simulator.getSimulationTime();
    	ArrayList<PushEntry> temp = new ArrayList<>();
    	ArrayList<Key> temp2 = new ArrayList<>();
    	peer.addCycleNumber(1);

		if (Boolean.getBoolean("jabs.becp.tracePtpReadiness") && peer.getNodeID() == 0 && peer.getCycleNumber() % 10 == 0) {
			BECPBlock block = peer.getBlockLocalCache().get(1);
			Map<String, Integer> phaseCounts = new TreeMap<>();
			for (Object item : peer.getNetwork().getAllNodes()) {
				BECPNode n = (BECPNode) item;
				BECPBlock b = n.getBlockLocalCache().get(1);
				String phase = b == null ? "NONE" : b.getState().name();
				phaseCounts.merge(phase, 1, Integer::sum);
			}
			System.out.println("PTP_DIAG"
					+ " time=" + currentTime
					+ " raw_size=" + (peer.getValue() / peer.getWeight())
					+ " active_size=" + peer.getEstimation()
					+ " suspected=" + peer.getCrashedNodes().size()
					+ " joined=" + peer.getJoinedNodes().size()
					+ " phase=" + (block == null ? "NONE" : block.getState())
					+ " propagation=" + (block == null ? Double.NaN : block.getVPropagation() / block.getWPropagation())
					+ " agreement=" + (block == null ? Double.NaN : block.getVAgreement() / block.getWAgreement())
					+ " phase_counts=" + phaseCounts);
		}
    	//System.out.println(peer.getValue()+"  "+peer.getWeight()+"  "+peer.getEstimation());

		if (PTP) advanceReadyFinalConfirmations(peer);
    	//***** SSEP (System Size Estimation Protocol)*****//
        if (SSEP) {
            peerValue = peer.getValue()/2;
            peerWeight = peer.getWeight()/2;
            peer.setValue(peerValue);
            peer.setWeight(peerWeight);
        }
        //##### SSEP (System Size Estimation Protocol)#####//
        //***** REAP (Robust Epidemic Aggregation Protocol)*****//
        if (REAP) {
            if(peer.getWeight()>0 && !peer.getConvergenceFlag()){ // detects Propagation phase
                peer.setCriticalPushFlag(true);
                //System.out.println("entered into a propagation phase at cycle "+ peer.getCycleNumber());
            } else if(peer.getConvergenceFlag()){
            	//peer.setCriticalPushFlag(false); 
            }
            peerValue = peer.getValue()/2;
            peerWeight = peer.getWeight()/2;
            peer.setValue(peerValue);
            peer.setWeight(peerWeight);
        }
        //##### REAP (Robust Epidemic Aggregation Protocol)#####//
        //***** REAP_PLUS (Robust Epidemic Aggregation Protocol)*****//
        if (REAP_PLUS) {
            peer.setCriticalPushFlag(true); // set Propagation phase for system size (always is active)
        	//****************Joining a Node*********************
        	if(tempJoinedEvent.size()>0) { // only check for NEWLY JOINED nodes
            	boolean correctSystemSize = true;
            	for(BECPBlock tempBlock:tempJoinedEvent.keySet()) {
            		BECPBlock peerCashBlock = peer.getBlockLocalCache().get(tempBlock.getHeight());
        			if (peerCashBlock != null && peerCashBlock.getHash() == tempBlock.getHash() && peerCashBlock.getState() != BECPBlock.State.COMMIT) {
        				correctSystemSize = false;
        				break;
        			}
        		}
            	if(correctSystemSize) {
              		if(WAIT_INFORM_TIMS.get(peer)==null) {
            			WAIT_INFORM_TIMS.put(peer, 1);
            		}else {
            			int value = WAIT_INFORM_TIMS.get(peer);
            			WAIT_INFORM_TIMS.put(peer, value + 1);
            		}
            		
            		if(WAIT_INFORM_TIMS.get(peer)==WAIT_INFORM_TIME) {
                		peer.getJoinedNodes().add(peer); // update the list of joined nodes to inform others.
                		//System.out.println("the system size corrected!");
                		tempJoinedEvent.clear();
                		WAIT_INFORM_TIMS.remove(peer);
            		}
            	}
        	}
        	//****************Joining a Node*********************
            //-------------------------------------------- 
            //check whether if it's time to correct the system size and inform others (CRASH).
            Iterator<Map.Entry<PushEntry, HashMap<BECPNode, ArrayList<BECPBlock>>>> iterator_1 = tempCrashedEvents_1.entrySet().iterator();
            while (iterator_1.hasNext()) {
                Map.Entry<PushEntry, HashMap<BECPNode, ArrayList<BECPBlock>>> crashEvent = iterator_1.next();
                HashMap<BECPNode, ArrayList<BECPBlock>> nodeBlocksMap = crashEvent.getValue();
              	boolean correctSystemSize = true;
              	BECPNode crashedNode = nodeBlocksMap.keySet().iterator().next();
              	ArrayList<BECPBlock> tempBlocks = nodeBlocksMap.get(crashedNode);
				if (peer.getLastObservedRecoveryHeartbeat(crashedNode) > crashEvent.getKey().getSuspectedHeartbeat()) {
					iterator_1.remove();
					WAIT_INFORM_TIMS.remove(crashedNode);
					continue;
				}
            	for(BECPBlock tempBlock:tempBlocks) {
            		BECPBlock peerCashBlock = peer.getBlockLocalCache().get(tempBlock.getHeight());
            		if (peerCashBlock != null && peerCashBlock.getHash() == tempBlock.getHash() && peerCashBlock.getState() != BECPBlock.State.COMMIT) {
            			correctSystemSize = false;
            			break;
            		}
            	}
            	if(correctSystemSize) { // correct the system size.
            		if(WAIT_INFORM_TIMS.get(crashedNode)==null) {
            			WAIT_INFORM_TIMS.put(crashedNode, 1);
            		}else {
            			int value = WAIT_INFORM_TIMS.get(crashedNode);
            			WAIT_INFORM_TIMS.put(crashedNode, value + 1);
            		}
            		
            		if(WAIT_INFORM_TIMS.get(crashedNode)==WAIT_INFORM_TIME) {
            			peer.suspectRecoveryMember(crashedNode, crashEvent.getKey().getSuspectedHeartbeat());
                		iterator_1.remove();
                		WAIT_INFORM_TIMS.remove(crashedNode);
            		}
            	}
            }
            //-------------------------------------------- 
            //System.out.println("entered into a propagation phase at cycle "+ peer.getCycleNumber());
            Iterator<PushEntry> iterator_2 = peer.getPushEntriesBuffer().iterator();
            while(iterator_2.hasNext()){
            	PushEntry pushEntry = iterator_2.next();
				/*
				* A terminal sender-side exchange must never restore its mass again.
				*/
				if (pushEntry.isRecoveryExchangeTerminal()) {
					continue;
				}
            	if((!pushEntry.isReceivedPull())) {
            		pushEntry.decrementTimeout();
            		if(pushEntry.getTimeout()==0) {
						boolean restored = pushEntry.transitionRecoveryExchangeState(RecoveryExchangeState.RESTORED);
						pushEntry.setSuspectedHeartbeat(peer.getLastObservedRecoveryHeartbeat((BECPNode) pushEntry.getDestination()));
						if (!restored) {
							throw new IllegalStateException(
							"Safety violation: sender recovery mass "
							+ "would be restored more than once for exchange "
							+ pushEntry.getRecoveryExchangeId()
							+ ".");
						}
            			//System.out.println("A churn was detected (by PULL MESSAGE) in node "+peer.getNodeID()+" (for node "+pushEntry.getDestination().getNodeID()+" from cycle "+ pushEntry.getCycleNumber()+") at cycle "+peer.getCycleNumber()+"; mass restoration was done!");
                		peerValue = peer.getValue()+pushEntry.getAggregationValue();
                        peerWeight = peer.getWeight()+pushEntry.getAggregationWeight();
                        peer.setValue(peerValue);
                        peer.setWeight(peerWeight);
                        //------------------------------------- ***** *****
                        ArrayList<BECPBlock> tempBlocks = new ArrayList<>();
                        for(Integer blockID:pushEntry.getReplicaBlockCache().keySet()) {
                        	ReplicaBlock replicaBlock = pushEntry.getReplicaBlockCache().get(blockID);
                        	if(peerBlockLocalCache.containsKey(blockID)) {
                            	BECPBlock becpBlock = peerBlockLocalCache.get(blockID);
                            	if (becpBlock.getHash() == replicaBlock.getBlockHash()) {
                            		if(becpBlock.getCycleNumber()<=pushEntry.getCycleNumber()) {
                            			tempBlocks.add(becpBlock);
                            		}
                                	becpBlock.setVPropagation(becpBlock.getVPropagation()+replicaBlock.getVPropagation());
                            		becpBlock.setWPropagation(becpBlock.getWPropagation()+replicaBlock.getWPropagation());
                            		becpBlock.setVAgreement(becpBlock.getVAgreement()+replicaBlock.getVAgreement());
                            		becpBlock.setWAgreement(becpBlock.getWAgreement()+replicaBlock.getWAgreement());
                            	}
                        	}
                        }
                        if(tempBlocks.size()>0) {
                        	HashMap<BECPNode, ArrayList<BECPBlock>> crashedNodeBlocks = new HashMap<>();
                        	crashedNodeBlocks.put((BECPNode) pushEntry.getDestination(), tempBlocks);
                            tempCrashedEvents_1.put(pushEntry, crashedNodeBlocks);
                        }else {
                    		peer.suspectRecoveryMember((BECPNode) pushEntry.getDestination(), pushEntry.getSuspectedHeartbeat());
                        }
                        
                        if(peer.getNeighborsLocalCache().contains(pushEntry.getDestination())) {
                            peer.getNeighborsLocalCache().remove(pushEntry.getDestination()); //********** (added) update the neighbours local cache
                        }
                        
            		}
            	}
            }
          
            peerValue = peer.getValue()/2;
            peerWeight = peer.getWeight()/2;
            peer.setValue(peerValue);
            peer.setWeight(peerWeight);
        }
        //##### REAP_PLUS (Robust Epidemic Aggregation Protocol)#####//
        //***** ARP (Adaptive Restart Protocol)*****//
        if(ARP) {
        	detectConvergence(peer, peer.getCycleNumber(), randomnessEngine);
            BECPScenario.push(peer, peer.getCycleNumber());
            copiedP = getArrayListFromPool3();
            copiedP = copyP(peer, copiedP);
            copiedA = peer.getA().clone();
            copiedC = peer.getC().clone();
        }
        //##### ARP (Adaptive Restart Protocol)#####//
        //***** NCP (Node Cache Protocol)*****//
        if(NCP) {
        	destination = getRandomNeighbor(peer, randomnessEngine); // the function getNode() for NCP (Node Cache Protocol).
        	copyNeighborCache = getArrayListFromPool1();
            copyNeighborCache.addAll(peer.getNeighborsLocalCache());
            copyNeighborCache.remove(destination);
        }
        //##### NCP (Node Cache Protocol)#####//
        if (EMP) {
        	if(peer.getNeighborsLocalCache().contains(peer)) {
        		//System.out.println("self key found: ");
        	}
        	
        	destination = getRandomNeighbor(peer, randomnessEngine);
        	copyNeighborCache = getArrayListFromPool7();
        	copyNeighborCache.addAll(peer.getNeighborsLocalCache());
        }
        //***** EMP+ (Expander Membership Protocol)*****//
        if(EMP_PLUS) {
        	if(peer.getMainCache().containsKey(peer)) {
        		System.out.println("self key found: ");
        	}
        	IMPs.put(peer.getCycleNumber(), false);
        	removeExpiredEntries(peer, peer.getHistoryCache(), HL);
        	long currentCycle = peer.getCycleNumber();
        	Map.Entry<BECPNode, Integer> oldestEntry = peer.getMainCache() // get the oldest node from main cache
        		    .entries()
        		    .stream()
        		    .max((e1, e2) -> Long.compare(
        		        currentCycle - e1.getValue(), 
        		        currentCycle - e2.getValue()  
        		    )) 
        		    .orElse(null);

        	if (oldestEntry != null) {
        	    destination = oldestEntry.getKey();
        	} else {
        	    throw new Error("destination is null!");
        	}
        	copyMainCache_s = getArrayListFromPool4();
        	copyMainCache_s.putAll(peer.getMainCache());
        }
        //##### EMP+ (Expander Membership Protocol)#####//
        //***** PTP (Phase Transition Protocol)*****//
        if (PTP) {
            for (BECPBlock becpBlock:peerBlockLocalCache.values()) {
                becpBlock.setVPropagation(becpBlock.getVPropagation()/2);
                becpBlock.setWPropagation(becpBlock.getWPropagation()/2);
                becpBlock.setVAgreement(becpBlock.getVAgreement()/2);
                becpBlock.setWAgreement(becpBlock.getWAgreement()/2);
            }
            copyBlockCache = getArrayListFromPool2();
            if(peerBlockLocalCache.size()>0){
                for (BECPBlock peerBlock:peerBlockLocalCache.values()) {
                    copyBlockCache.put(peerBlock.getHeight(), peerBlock.clone());
                }
            }
        }
        //##### PTP (Phase Transition Protocol)#####//
        //***** ECP(Epidemic Consensus Protocol)*****//
        if (ECP) {
            for (BECPBlock becpBlock:peerBlockLocalCache.values()) {
                becpBlock.setVDataAggregation(becpBlock.getVDataAggregation()/2);
                becpBlock.setWDataAggregation(becpBlock.getWDataAggregation()/2);
                becpBlock.setVDataConvergence(becpBlock.getVDataConvergence()/2);
                becpBlock.setVDataAgreement(becpBlock.getVDataAgreement()/2);
                becpBlock.setWeightValue(becpBlock.getWeightValue()/2);
                becpBlock.setLeader(becpBlock.getLeader());
                becpBlock.setCycleNumber(peer.getCycleNumber()); // REAP protocol
            }
            copyBlockCache = getArrayListFromPool2();
            if(peerBlockLocalCache.size()>0){
                for (BECPBlock peerBlock:peerBlockLocalCache.values()) {
                    copyBlockCache.put(peerBlock.getHeight(), peerBlock.clone());
                }
            }
        }
        //##### ECP(Epidemic Consensus Protocol)#####//
        //***** Perform PUSH *****//
		RecoveryExchangeId recoveryExchangeId = null;
		if (REAP_PLUS && peer.getCriticalPushFlag()) {
			recoveryExchangeId = peer.createRecoveryExchangeId();
		}
        performPush(peer, destination, peerValue, peerWeight, copyNeighborCache, copyBlockCache, copyMainCache_s, recoveryExchangeId);
        //##### Perform PUSH #####//
        simulator.putEvent(new NodeCycleEvent<BECPNode>(peer), BECPScenario.CYCLE_TIME);
        //System.out.println("next event was set to "+simulator.getSimulationTime()+BECPScenario.CYCLETIME+" for node "+peer.getNodeID());
        //*System.out.println("sent a push from "+peer.getNodeID()+" to "+destination.getNodeID()+" at cycle "+peer.getCycleNumber());
        //System.out.println("a simulationEvent inserted by node "+peer.getNodeID()+" (queue size: "+simulator.getNumOfEvents()+") at "+simulator.getSimulationTime());
        //***** REAP (Robust Epidemic Aggregation Protocol)*****//
        if (REAP) {
            if(peer.getCriticalPushFlag()){ // insert critical push in PushEntriesBuffer.
            	HashMap<Integer, ReplicaBlock> replicaBlockCache = new HashMap<>();
                peer.getPushEntriesBuffer().add(new PushEntry(destination, peer.getCycleNumber(), PULL_TIMEOUT, peer.getValue(), peer.getWeight(),replicaBlockCache));
            }
            temp.clear();
            for(PushEntry pushEntry:peer.getPushEntriesBuffer()){
                if(pushEntry.getCycleNumber()<peer.getCycleNumber()){
            		this.peerBlockchainNode.gossipMessage( // perform RePush.
                            new GossipMessage(
                            		new GossipMessageBuilder().setCycleNumber(pushEntry.getCycleNumber()).setValue(pushEntry.getAggregationValue()).setWeight(pushEntry.getAggregationWeight()).setNeighborsLocalCache(copyNeighborCache).setBlockLocalCache(copyBlockCache).setCriticalPushFlag(true).setIsReceivedPull(false).setIsNewJoined(false).buildPushGossip(this.peerBlockchainNode, getSizeOfBlocks(copyBlockCache))
                            ), pushEntry.getDestination());
                    temp.add(pushEntry);
                    //*System.out.println("sent a RePush from "+peer.getNodeID()+" to "+pushEntry.getDestination().getNodeID()+ " for cycle "+pushEntry.getCycleNumber());
                }
            }
            if(temp.size()>0){
                for(PushEntry pushEntry:temp){
                    peer.getPushEntriesBuffer().remove(pushEntry);
                }
            }
            temp2.clear();
            for (Key keyEntry:peer.getRecoveryCache().keySet()) { // perform churn detection and mass correction.
            	RecoveryEntry valueEntry = peer.getRecoveryCache().get(keyEntry);
            	valueEntry.decrementTimeout();
                if(valueEntry.getTimeout()==0){ // timeout value expired, failure detection, correct mass.
                	//System.out.println("A churn was detected in node "+peer.getNodeID()+" (for node "+valueEntry.getSender().getNodeID()+" from cycle "+ keyEntry.getCycleNumber()+") at cycle "+peer.getCycleNumber()+"; mass restoration was done!");
                    peerValue = peer.getValue()+valueEntry.getReplicaValue();
                    peerWeight = peer.getWeight()+valueEntry.getReplicaWeight();
                    peer.setValue(peerValue);
                    peer.setWeight(peerWeight);
                    temp2.add(keyEntry);
                }
            }
            if(temp2.size()>0){
                for(Key entry:temp2){
                    peer.getRecoveryCache().remove(entry);
                }
            }
        }
        //##### REAP (Robust Epidemic Aggregation Protocol)#####//
        //***** REAP_PLUS (Robust Epidemic Aggregation Protocol)*****//
        if (REAP_PLUS) {
            if(peer.getCriticalPushFlag()){ // insert critical push in PushEntriesBuffer.
            	//------------------------------------- ***** *****
            	HashMap<Integer, ReplicaBlock> replicaBlockCache = new HashMap<>();
            	if(peerBlockLocalCache.size()>0) {
                	for (BECPBlock becpBlock:peerBlockLocalCache.values()) {
                		ReplicaBlock replicaBlock = new ReplicaBlock();
                		replicaBlock.setVPropagation(becpBlock.getVPropagation());
                		replicaBlock.setWPropagation(becpBlock.getWPropagation());
                		replicaBlock.setVAgreement(becpBlock.getVAgreement());
                		replicaBlock.setWAgreement(becpBlock.getWAgreement());
                		replicaBlock.setBlockCreator(becpBlock.getCreator());
						replicaBlock.setBlockHash(becpBlock.getHash());
                		replicaBlockCache.put(becpBlock.getHeight(), replicaBlock);
                	}
            	}
            	//------------------------------------- ***** *****
				PushEntry pushEntry = new PushEntry(destination, peer.getCycleNumber(), PULL_TIMEOUT, peer.getValue(), peer.getWeight(), replicaBlockCache);
				pushEntry.setRecoveryExchangeId(recoveryExchangeId);
				peer.getPushEntriesBuffer().add(pushEntry);       
			}
            temp.clear();
            for(PushEntry pushEntry:peer.getPushEntriesBuffer()){
                if(pushEntry.getCycleNumber()<peer.getCycleNumber()){
                	if(pushEntry.isReceivedPull()) { 
                		this.peerBlockchainNode.gossipMessage( // perform a RePush.
                                new GossipMessage(
                                		new GossipMessageBuilder().setCycleNumber(pushEntry.getCycleNumber()).setValue(pushEntry.getAggregationValue()).setWeight(pushEntry.getAggregationWeight()).setNeighborsLocalCache(copyNeighborCache).setBlockLocalCache(copyBlockCache).setCriticalPushFlag(true).setIsReceivedPull(pushEntry.isReceivedPull()).setRecoveryRePush(true).setCrashedNodes(peer.getCrashedNodes()).setJoinedNodes(peer.getJoinedNodes()).setIsNewJoined(false).setRecoveryExchangeId(pushEntry.getRecoveryExchangeId()).buildPushGossip(this.peerBlockchainNode, getSizeOfBlocks(copyBlockCache))
                                ), pushEntry.getDestination());
                        
                        temp.add(pushEntry);
                        //*System.out.println("sent a RePush from "+peer.getNodeID()+" to "+pushEntry.getDestination().getNodeID()+ " for cycle "+pushEntry.getCycleNumber());
                	}else if(pushEntry.getTimeout()==0){
                		this.peerBlockchainNode.gossipMessage( // perform a notification RePush.
                				new GossipMessage(
                                		new GossipMessageBuilder().setCycleNumber(pushEntry.getCycleNumber()).setValue(pushEntry.getAggregationValue()).setWeight(pushEntry.getAggregationWeight()).setNeighborsLocalCache(copyNeighborCache).setBlockLocalCache(copyBlockCache).setCriticalPushFlag(true).setIsReceivedPull(pushEntry.isReceivedPull()).setRecoveryRePush(true).setCrashedNodes(peer.getCrashedNodes()).setJoinedNodes(peer.getJoinedNodes()).setIsNewJoined(false).setRecoveryExchangeId(pushEntry.getRecoveryExchangeId()).buildPushGossip(this.peerBlockchainNode, getSizeOfBlocks(copyBlockCache))
                				), pushEntry.getDestination());
                
                        temp.add(pushEntry);
                        //*System.out.println("sent a notification RePush from "+peer.getNodeID()+" to "+pushEntry.getDestination().getNodeID()+ " for cycle "+pushEntry.getCycleNumber());
                	}
                }
            }
            if(temp.size()>0){
                for(PushEntry pushEntry:temp){
                    peer.getPushEntriesBuffer().remove(pushEntry);
                }
            }
            //--------------------------------------------- 
            //check whether if it's time to correct the system size and inform others.
            Iterator<Map.Entry<RecoveryEntry, HashMap<BECPNode, ArrayList<BECPBlock>>>> iterator = tempCrashedEvents_2.entrySet().iterator();
            while (iterator.hasNext()) {  
				Map.Entry<RecoveryEntry, HashMap<BECPNode, ArrayList<BECPBlock>>> crashEvent = iterator.next();
                HashMap<BECPNode, ArrayList<BECPBlock>> nodeBlockMap = crashEvent.getValue();
              	boolean correctSystemSize = true;
              	BECPNode crashedNode = nodeBlockMap.keySet().iterator().next();
              	ArrayList<BECPBlock> tempBlocks = nodeBlockMap.get(crashedNode);
				if (crashEvent.getKey().isRecoveryExchangeTerminal() || peer.getLastObservedRecoveryHeartbeat(crashedNode) > crashEvent.getKey().getSuspectedHeartbeat()) {
					iterator.remove();
					WAIT_INFORM_TIMS.remove(crashedNode);
					continue;
				}
            	for(BECPBlock tempBlock:tempBlocks) {
            		BECPBlock peerCashBlock = peer.getBlockLocalCache().get(tempBlock.getHeight());
            		if (peerCashBlock != null && peerCashBlock.getHash() == tempBlock.getHash() && peerCashBlock.getState() != BECPBlock.State.COMMIT) {
            			correctSystemSize = false;
            			break;
            		}
            	}
            	if(correctSystemSize) { // correct the system size.
            		if(WAIT_INFORM_TIMS.get(crashedNode)==null) {
            			WAIT_INFORM_TIMS.put(crashedNode, 1);
            		}else {
            			int value = WAIT_INFORM_TIMS.get(crashedNode);
            			WAIT_INFORM_TIMS.put(crashedNode, value + 1);
            		}
            		
            		if(WAIT_INFORM_TIMS.get(crashedNode)==WAIT_INFORM_TIME) {
            			peer.suspectRecoveryMember(crashedNode, crashEvent.getKey().getSuspectedHeartbeat());
                		iterator.remove();
                		WAIT_INFORM_TIMS.remove(crashedNode);
            		}
            	}
            }
            //--------------------------------------------- 
			for (RecoveryEntry recoveryEntry : peer.getRecoveryExchangeCache().values()) {
				if (recoveryEntry.isRecoveryExchangeTerminal() || recoveryEntry.getRecoveryExchangeState() == RecoveryExchangeState.PROVISIONALLY_RESTORED) {
					continue;
				}
				recoveryEntry.decrementTimeout();
				if (recoveryEntry.getTimeout() == 0) {recoveryEntry.transitionRecoveryExchangeState(RecoveryExchangeState.PROVISIONALLY_RESTORED);
					BECPNode suspectedSender = (BECPNode) recoveryEntry.getSender();
					recoveryEntry.setSuspectedHeartbeat(peer.getLastObservedRecoveryHeartbeat(suspectedSender));
					applyReceiverRecoveryCorrection(peer, recoveryEntry, 1);
					ArrayList<BECPBlock> affectedBlocks = new ArrayList<>();
					Set<Integer> heights = new HashSet<>(recoveryEntry.getReplicaBlockCache().keySet());
					heights.addAll(recoveryEntry.getIncomingPushBlockCache().keySet());
					for (Integer height : heights) {
						BECPBlock block = peerBlockLocalCache.get(height);
						ReplicaBlock pullReplica = recoveryEntry.getReplicaBlockCache().get(height);
						ReplicaBlock pushReplica = recoveryEntry.getIncomingPushBlockCache().get(height);
						if (block != null && block.getCycleNumber() <= recoveryEntry.getCycleNumber() && ((pullReplica != null && block.getHash() == pullReplica.getBlockHash()) || (pushReplica != null && block.getHash() == pushReplica.getBlockHash()))) {
							affectedBlocks.add(block);
						}
					}

					if (affectedBlocks.isEmpty()) {
						peer.suspectRecoveryMember(suspectedSender, recoveryEntry.getSuspectedHeartbeat());
					} else {
						HashMap<BECPNode, ArrayList<BECPBlock>> event = new HashMap<>();
						event.put(suspectedSender, affectedBlocks);
						tempCrashedEvents_2.put(recoveryEntry, event);
					}

					peer.getNeighborsLocalCache().remove(suspectedSender);
					// Retain both replicas until the sender's outcome is known.
				}
			}
            //-------------------------------------
        }
        //##### REAP_PLUS (Robust Epidemic Aggregation Protocol)#####//
        //***** PTP (Phase Transition Protocol)*****//
        if (PTP) {
            numOfParticipants = peer.getEstimation(); // get the actual system size, including the number of crashed nodes..
            //System.out.println(numOfParticipants);
            for (BECPBlock becpBlock:peerBlockLocalCache.values()) {
                vPropagation = becpBlock.getVPropagation();
                wPropagation = becpBlock.getWPropagation();
                vAgreement = becpBlock.getVAgreement();
                wAgreement = becpBlock.getWAgreement();
                switch (becpBlock.getState()) {
                    case PROPAGATION:
                        if ((numOfParticipants > 0) && (Math.abs((numOfParticipants - (vPropagation / wPropagation))/numOfParticipants) <= EPSILON_1)) {
                        	int currentValue = propagationCyclesPTP.getOrDefault(becpBlock, 0);
                        	propagationCyclesPTP.put(becpBlock, currentValue + 1);
                            if (propagationCyclesPTP.get(becpBlock) == MIN_CONSECUTIVE_CYCLES_THRESHOLD) { // AGREEMENT STATE
                                //System.out.println("Agreement occurred in node "+peer.getNodeID()+" for block "+ becpBlock.getHeight()+" at "+simulator.getSimulationTime());
                            	becpBlock.setState(BECPBlock.State.AGREEMENT);
                            	if(!tempJoinedEvent.containsKey(becpBlock)) {
                            		becpBlock.setVAgreement(vAgreement + 1);
                            	}
                                propagationCyclesPTP.put(becpBlock, 0);
                            }
                        } else {
                        	propagationCyclesPTP.put(becpBlock, 0); // reset the counter.
                        }
                        break;
                    case AGREEMENT:
                    	if ((numOfParticipants > 0) && (Math.abs((numOfParticipants - (vAgreement / wAgreement))/numOfParticipants) <= EPSILON_2)) {
                    		int currentValue = agreementCyclesPTP.getOrDefault(becpBlock, 0);
                        	agreementCyclesPTP.put(becpBlock, currentValue + 1);
							if (agreementCyclesPTP.get(becpBlock) == MIN_CONSECUTIVE_CYCLES_THRESHOLD) { // CONFIRMATION STATE
								// Fix M_h and sigma_h before entering the confirmation phase.
								peer.getOrCreateMembershipSnapshot(becpBlock.getHeight());
								becpBlock.setState(BECPBlock.State.CONFIRMATION);
								agreementCyclesPTP.put(becpBlock, 0);
							}
                        } else {
                        	agreementCyclesPTP.put(becpBlock, 0); // reset the counter.
                        }
                        break;
					case CONFIRMATION:
						if (!isParentCommittedLocally(peer, becpBlock)) {
							break;
						}
						MembershipSnapshot membershipSnapshot = peer.getOrCreateMembershipSnapshot(becpBlock.getHeight());
						Hash savedVote = peer.getPersistentFinalVote(becpBlock.getHeight());
						boolean finalVoteRecorded = (savedVote == null || savedVote == becpBlock.getHash()) && finalVoteWaitingPeriodElapsed(peer, becpBlock) && peer.recordPersistentFinalVote(becpBlock.getHeight(), becpBlock);
						if (finalVoteRecorded) {
							if (!membershipSnapshot.containsMember(peer.getNodeID())) {
								throw new IllegalStateException(
										"Node "
										+ peer.getNodeID()
										+ " is not a member of M_h at height "
										+ becpBlock.getHeight()
										+ ".");
							}
							peer.recordFinalConfirmation(becpBlock.getHeight(), becpBlock, peer.getNodeID());
						}

						int confirmationCount = peer.getFinalConfirmationCount(becpBlock.getHeight(), becpBlock);
						int quorumSize = membershipSnapshot.getQuorumSize();
						boolean quorumReached = confirmationCount >= quorumSize;
						boolean parentCommitted = isParentCommittedLocally(peer, becpBlock);

						if (quorumReached && parentCommitted) {
							becpBlock.setState(BECPBlock.State.COMMIT);
							BECPScenario.consensusTimes.add(peer.getSimulator().getSimulationTime() - becpBlock.getCreationTime());
							/*
							* The committed ledger is protocol state, not optional logging.
							* It must always be updated because parent-commit checks and
							* committed-block immutability depend on it.
							*/
							this.confirmedBlocks.add((B) becpBlock);
							peer.addToLocalLedger(becpBlock);
							orderLedger(peer, peer.getLocalLedger());

							if (WRITE_CONSENSUS_LOGS && writer != null) {
								writer.println(
										"Consensus occurred in node "
										+ peer.getNodeID()
										+ " for the block "
										+ becpBlock.getHeight()
										+ " at "
										+ currentTime
										+ " with "
										+ confirmationCount
										+ "/"
										+ quorumSize
										+ " final confirmations.");

								writer.flush();
							}

							if (becpBlock.getHeight() > peer.getLastConfirmedBlock().getHeight()) {
								peer.setLastConfirmedBlock(becpBlock);
							}
						}

						break;
                }
            }
			advanceReadyFinalConfirmations(peer);
            if(peerBlockLocalCache.size() > 0) {
            	//System.out.println(peerBlockLocalCache.size());
                Iterator<Map.Entry<Integer, BECPBlock>> iterator = peerBlockLocalCache.entrySet().iterator();
                while (iterator.hasNext()) {
                    Map.Entry<Integer, BECPBlock> entry = iterator.next();
                    BECPBlock block = entry.getValue();
                    if ((block.getState()==BECPBlock.State.COMMIT)&&(block.getHeight()+30<peer.getLastConfirmedBlock().getHeight())) {
                    	//iterator.remove(); *********TO DO**********
                        //removedCachedBlocks.add(block.getHeight());
                    }
                }
            }
        }
        //##### PTP (Phase Transition Protocol)#####//
        //***** ECP (Epidemic Consensus Protocol)*****//
        if(ECP) {
        	Map.Entry<Integer, BECPBlock> peerEntry = peer.getBlockLocalCache().entrySet().iterator().next();
         	BECPBlock becpBlock = peerEntry.getValue();
            double Vc = becpBlock.getVDataConvergence();
            double Va = becpBlock.getVDataAgreement();
            double W = becpBlock.getWeightValue();
            int newLeader = becpBlock.getLeader();
            switch (peer.getState()){
            	case AGGREGATION:
            		if(coefficientOfVariance(peer.getECPQueue())<=EPSILON_1) {
            			aggregationCyclesECP++;
            			if(aggregationCyclesECP==MIN_CONSECUTIVE_CYCLES_THRESHOLD) {
            				peer.setState(BECPNode.State.CONVERGENCE);
            				becpBlock.setVDataConvergence(Vc+1);
            				aggregationCyclesECP=0;
            			}
            		}else {
            			aggregationCyclesECP=0; // reset the counter.
            		}
                    if (lastTimeLeader == newLeader) {
                    	unchangedLeaderCyclesECP++;  
                    	//System.out.println(unchangedLeaderCyclesECP);
                        if (unchangedLeaderCyclesECP == MIN_CONSECUTIVE_CYCLES_THRESHOLD-1) {
               				unchangedLeaderCyclesECP=0;
            				if(newLeader==this.peerBlockchainNode.getNodeID()) {
            					becpBlock.setWeightValue(1);
            					System.out.println("the leader is: "+peer.getLeader()); //**************
            				}
                        }
                    } else {
                    	lastTimeLeader = newLeader;  // Update the leader.
                        unchangedLeaderCyclesECP=0;  // Reset the unchanged cycles counter
                    }
            		break;
            	case CONVERGENCE:
            		if(Math.abs((peer.getEstimation()-(Vc/W))/peer.getEstimation())<=EPSILON_2) {
            			convergenceCyclesECP++;
            			if(convergenceCyclesECP==MIN_CONSECUTIVE_CYCLES_THRESHOLD) {
            				peer.setState(BECPNode.State.AGREEMENT);
            				becpBlock.setVDataAgreement(Va+1);
            				convergenceCyclesECP=0;
            			}
            		}else {
            			convergenceCyclesECP=0; // reset the counter.
            		}
            		break;
            	case AGREEMENT:
            		if(Math.abs((peer.getEstimation()-(Va/W))/peer.getEstimation())<=EPSILON_2) {
            			agreementCyclesECP++;
            			if(agreementCyclesECP==MIN_CONSECUTIVE_CYCLES_THRESHOLD) {
            				agreementCyclesECP=0;
            				peer.setState(BECPNode.State.COMMIT);
            				peer.setLastConfirmedBlock(becpBlock);
            				this.confirmedBlocks.add((B) becpBlock); // update the blockchain-local ledger.
            				peer.addToLocalLedger(becpBlock);
            				BECPScenario.consensusTimes.add(peer.getSimulator().getSimulationTime()-becpBlock.getCreationTime()); // record the consensus time.
            				writer.println("The node "+peer.getNodeID()+" has reached the COMMIT state on the value: "+peer.getVDataAggregation());
            				writer.flush();
            			}
            		}else {
            			agreementCyclesECP=0;
            		}
            		break;
            }
        }
        //##### ECP (Epidemic Consensus Protocol)#####//
        setCurrentMainChainHead(this.confirmedBlocks);
    	//System.out.println("New Cycle: Recovery cache size is "+peer.getRecoveryCache().size()+ " for node "+ peer.nodeID+" at "+peer.getSimulator().getSimulationTime());
    	//System.out.println("Push Entry cache size is "+peer.getPushEntriesBuffer().size()+ " for node "+ peer.nodeID);
    }

	private void performPull(final BECPNode peer, final BECPNode sender, final double peerValue, final double peerWeight,
			ArrayList<BECPNode> copyNeighborCache, final HashMap<Integer, BECPBlock> copyBlockCache,
			final LinkedHashSet<BECPBlock> updatedLedger, final BECPNode d, final Multimap<BECPNode, Integer> donatedCache, final Multimap<BECPNode, Integer> mainCache_d, final RecoveryExchangeId recoveryExchangeId) {
        if(REAP_PLUS&&NCP) {
        	this.peerBlockchainNode.gossipMessage( 
                    new GossipMessage(
                    		new GossipMessageBuilder()
                    		.setCycleNumber(peer.getCycleNumber())
                    		.setValue(peerValue).setWeight(peerWeight)
                    		.setNeighborsLocalCache(copyNeighborCache)
                    		.setBlockLocalCache(copyBlockCache)
                    		.setCriticalPushFlag(peer.getCriticalPushFlag())
                    		.setCrashedNodes(peer.getCrashedNodes())
                    		.setJoinedNodes(peer.getJoinedNodes())
                    		.setLocalLedger(updatedLedger)
							.setRecoveryExchangeId(recoveryExchangeId)
							.setFinalConfirmationBitmaps(peer.getFinalConfirmationBitmaps())
                    		.buildPullGossip(peer, getSizeOfBlocks(copyBlockCache))
                    ), sender);
        } else if(REAP_PLUS&&EMP_PLUS) {
        	this.peerBlockchainNode.gossipMessage( 
                    new GossipMessage(
                    		new GossipMessageBuilder()
                    		.setCycleNumber(peer.getCycleNumber())
                    		.setValue(peerValue)
                    		.setWeight(peerWeight)
                    		.setBlockLocalCache(copyBlockCache)
                    		.setCriticalPushFlag(peer.getCriticalPushFlag())
                    		.setCrashedNodes(peer.getCrashedNodes())
                    		.setJoinedNodes(peer.getJoinedNodes())
                    		.setD(d)
                    		.setDonatedCache(donatedCache)
                    		.setMainCache_d(mainCache_d)
                    		.setRecoveryExchangeId(recoveryExchangeId)
							.setFinalConfirmationBitmaps(peer.getFinalConfirmationBitmaps())
                    		.buildPullGossip(peer, getSizeOfBlocks(copyBlockCache))
                    ), sender);
        } else if(REAP&&NCP) {
        	this.peerBlockchainNode.gossipMessage( 
                    new GossipMessage(
                    		new GossipMessageBuilder()
                    		.setCycleNumber(peer.getCycleNumber())
                    		.setValue(peerValue).setWeight(peerWeight)
                    		.setNeighborsLocalCache(copyNeighborCache)
                    		.setBlockLocalCache(copyBlockCache)
                    		.setCriticalPushFlag(peer.getCriticalPushFlag())
							.setFinalConfirmationBitmaps(peer.getFinalConfirmationBitmaps())
                    		.buildPullGossip(peer, getSizeOfBlocks(copyBlockCache))
                    ), sender);
        } else if(REAP&&EMP_PLUS) {
        	this.peerBlockchainNode.gossipMessage( 
                    new GossipMessage(
                    		new GossipMessageBuilder()
                    		.setCycleNumber(peer.getCycleNumber())
                    		.setValue(peerValue)
                    		.setWeight(peerWeight)
                    		.setBlockLocalCache(copyBlockCache)
                    		.setCriticalPushFlag(peer.getCriticalPushFlag())
                    		.setD(d)
                    		.setDonatedCache(donatedCache)
                    		.setMainCache_d(mainCache_d)
							.setFinalConfirmationBitmaps(peer.getFinalConfirmationBitmaps())
                    		.buildPullGossip(peer, getSizeOfBlocks(copyBlockCache))
                    ), sender);
        } else if(SSEP&&NCP) {
        	this.peerBlockchainNode.gossipMessage( 
                    new GossipMessage(
                    		new GossipMessageBuilder()
                    		.setCycleNumber(peer.getCycleNumber())
                    		.setValue(peerValue)
                    		.setWeight(peerWeight)
                    		.setNeighborsLocalCache(copyNeighborCache)
                    		.setBlockLocalCache(copyBlockCache)
							.setFinalConfirmationBitmaps(peer.getFinalConfirmationBitmaps())
                    		.buildPullGossip(this.peerBlockchainNode, getSizeOfBlocks(copyBlockCache))
                    ), sender);
            
        } else if(SSEP&&EMP_PLUS) {
        	this.peerBlockchainNode.gossipMessage( 
                    new GossipMessage(
                    		new GossipMessageBuilder()
                    		.setCycleNumber(peer.getCycleNumber())
                    		.setValue(peerValue)
                    		.setWeight(peerWeight)
                    		.setBlockLocalCache(copyBlockCache)
                    		.setD(d)
                    		.setDonatedCache(donatedCache)
                    		.setMainCache_d(mainCache_d)
							.setFinalConfirmationBitmaps(peer.getFinalConfirmationBitmaps())
                    		.buildPullGossip(peer, getSizeOfBlocks(copyBlockCache))
                    ), sender);
        } else if(SSEP&&EMP) {
        	this.peerBlockchainNode.gossipMessage( 
                    new GossipMessage(
                    		new GossipMessageBuilder()
                    		.setCycleNumber(peer.getCycleNumber())
                    		.setValue(peerValue)
                    		.setWeight(peerWeight)
                    		.setBlockLocalCache(copyBlockCache)
                    		.setD(d)
                    		.setNeighborsLocalCache(copyNeighborCache)
							.setFinalConfirmationBitmaps(peer.getFinalConfirmationBitmaps())
                    		.buildPullGossip(peer, getSizeOfBlocks(copyBlockCache))
                    ), sender);
        }
	}
	
	private void performPush(final BECPNode peer, final BECPNode destination, final double peerValue, final double peerWeight,
			final ArrayList<BECPNode> copyNeighborCache, final HashMap<Integer, BECPBlock> copyBlockCache, final Multimap<BECPNode, Integer> cache_s, final RecoveryExchangeId recoveryExchangeId) {
        if(REAP_PLUS&&NCP) {
        	this.peerBlockchainNode.gossipMessage( 
                    new GossipMessage(
                    		new GossipMessageBuilder()
                    		.setCycleNumber(peer.getCycleNumber())
                    		.setValue(peerValue)
                    		.setWeight(peerWeight)
                    		.setNeighborsLocalCache(copyNeighborCache)
                    		.setBlockLocalCache(copyBlockCache)
                    		.setCriticalPushFlag(peer.getCriticalPushFlag())
                    		.setIsReceivedPull(false)
                    		.setCrashedNodes(peer.getCrashedNodes())
                    		.setJoinedNodes(peer.getJoinedNodes())
                    		.setIsNewJoined(false)
							.setRecoveryExchangeId(recoveryExchangeId)
							.setFinalConfirmationBitmaps(peer.getFinalConfirmationBitmaps())
                    		.buildPushGossip(this.peerBlockchainNode, getSizeOfBlocks(copyBlockCache))
                    ), destination);
        } else if(REAP_PLUS&&EMP_PLUS) {
            this.peerBlockchainNode.gossipMessage( 
                    new GossipMessage(
                    		new GossipMessageBuilder()
                    		.setCycleNumber(peer.getCycleNumber())
                    		.setValue(peerValue)
                    		.setWeight(peerWeight)
                    		.setBlockLocalCache(copyBlockCache)
                    		.setCriticalPushFlag(peer.getCriticalPushFlag())
                    		.setIsReceivedPull(false)
                    		.setCrashedNodes(peer.getCrashedNodes())
                    		.setJoinedNodes(peer.getJoinedNodes())
                    		.setIsNewJoined(false)
                    		.setMainCache_S(cache_s)
                    		.setD(null)
                    		.setV_d(Integer.MAX_VALUE)
                    		.setH(0)
							.setRecoveryExchangeId(recoveryExchangeId)
							.setFinalConfirmationBitmaps(peer.getFinalConfirmationBitmaps())
                    		.buildPushGossip(this.peerBlockchainNode, getSizeOfBlocks(copyBlockCache))
                    ), destination);
        } else if(REAP&&NCP) {
            this.peerBlockchainNode.gossipMessage( 
                    new GossipMessage(
                    		new GossipMessageBuilder()
                    		.setCycleNumber(peer.getCycleNumber())
                    		.setValue(peerValue)
                    		.setWeight(peerWeight)
                    		.setNeighborsLocalCache(copyNeighborCache)
                    		.setBlockLocalCache(copyBlockCache)
                    		.setCriticalPushFlag(peer.getCriticalPushFlag())
							.setFinalConfirmationBitmaps(peer.getFinalConfirmationBitmaps())
                    		.buildPushGossip(this.peerBlockchainNode, getSizeOfBlocks(copyBlockCache))
                    ), destination);
        } else if(REAP&&EMP_PLUS) {
        	this.peerBlockchainNode.gossipMessage( 
                    new GossipMessage(
                    		new GossipMessageBuilder()
                    		.setCycleNumber(peer.getCycleNumber())
                    		.setValue(peerValue)
                    		.setWeight(peerWeight)
                    		.setBlockLocalCache(copyBlockCache)
                    		.setCriticalPushFlag(peer.getCriticalPushFlag())
                    		.setMainCache_S(cache_s)
                    		.setD(null)
                    		.setV_d(Integer.MAX_VALUE)
                    		.setH(0)
							.setFinalConfirmationBitmaps(peer.getFinalConfirmationBitmaps())
                    		.buildPushGossip(this.peerBlockchainNode, getSizeOfBlocks(copyBlockCache))
                    ), destination);
        } else if(SSEP&&NCP) {
        	this.peerBlockchainNode.gossipMessage( 
                    new GossipMessage(
                    		new GossipMessageBuilder()
                    		.setCycleNumber(peer.getCycleNumber())
                    		.setValue(peerValue)
                    		.setWeight(peerWeight)
                    		.setNeighborsLocalCache(copyNeighborCache)
                    		.setBlockLocalCache(copyBlockCache)
							.setFinalConfirmationBitmaps(peer.getFinalConfirmationBitmaps())
                    		.buildPushGossip(peer, getSizeOfBlocks(copyBlockCache))
                    ), destination);
        	
        } else if(SSEP&&EMP_PLUS) {
        	this.peerBlockchainNode.gossipMessage( 
                    new GossipMessage(
                    		new GossipMessageBuilder()
                    		.setCycleNumber(peer.getCycleNumber())
                    		.setValue(peerValue)
                    		.setWeight(peerWeight)
                    		.setBlockLocalCache(copyBlockCache)
                    		.setMainCache_S(cache_s)
                    		.setD(null)
                    		.setV_d(Integer.MAX_VALUE)
                    		.setH(0)
							.setFinalConfirmationBitmaps(peer.getFinalConfirmationBitmaps())
                    		.buildPushGossip(this.peerBlockchainNode, getSizeOfBlocks(copyBlockCache))
                    ), destination);
        } else if(SSEP&&EMP) {
        	this.peerBlockchainNode.gossipMessage( 
                    new GossipMessage(
                    		new GossipMessageBuilder()
                    		.setCycleNumber(peer.getCycleNumber())
                    		.setValue(peerValue)
                    		.setWeight(peerWeight)
                    		.setBlockLocalCache(copyBlockCache)
                    		.setNeighborsLocalCache(copyNeighborCache)
                    		.setD(null)
                    		.setV_d(Integer.MAX_VALUE)
                    		.setH(0)
							.setFinalConfirmationBitmaps(peer.getFinalConfirmationBitmaps())
                    		.buildPushGossip(this.peerBlockchainNode, getSizeOfBlocks(copyBlockCache))
                    ), destination);
        }
	}
	
	private Multimap<BECPNode, Integer> unionMultimap(BECPNode node, Multimap<BECPNode, Integer> cache_2, Multimap<BECPNode, Integer> historyCache) {
	    Multimap<BECPNode, Integer> unionMap = ArrayListMultimap.create();
	    
	    unionMap.putAll(cache_2);
	    for (BECPNode key : historyCache.keySet()) {
	        if (!unionMap.containsKey(key)) {
	            unionMap.putAll(key, historyCache.get(key));
	        }
	    }

	    return unionMap;
	}
	
	private int computeTotalCacheSize(Multimap<BECPNode, Integer> mainCache, Multimap<BECPNode, Integer> mainCache_S,
			Multimap<BECPNode, Integer> reserveCache) {
		
	    Set<BECPNode> uniqueEntries = new HashSet<>();

	    uniqueEntries.addAll(mainCache.keySet());
	    uniqueEntries.addAll(mainCache_S.keySet());
	    uniqueEntries.addAll(reserveCache.keySet());

	    return uniqueEntries.size();
	}
	
	public int computeSimilarity(Multimap<BECPNode, Integer> cache_1, Multimap<BECPNode, Integer> cache_2) {
		Set<BECPNode> cache_1_Keys = cache_1.keySet();
		Set<BECPNode> cache_2_Keys = cache_2.keySet();

		Set<BECPNode> intersection = new HashSet<>(cache_1_Keys);
		intersection.retainAll(cache_2_Keys); 

		return intersection.size();
	}
	
	public int computeSimilarity(ArrayList<BECPNode> cache_1, ArrayList<BECPNode> cache_2) {
		HashSet<BECPNode> intersection = new HashSet<>(cache_1); 
		
		intersection.retainAll(cache_2); // Keep only elements that are also in cache_2

	    return intersection.size(); 
	}
	
	private void removeExpiredEntries(BECPNode node, Multimap<BECPNode, Integer> historyCache, int hl) {
	    historyCache.entries().removeIf(entry -> (node.getCycleNumber()-entry.getValue()) > hl);
	}
	
	private void IMP(BECPNode node, BECPPull<B> message, RandomnessEngine randomnessEngine) { // Interleave Management Procedure
		Multimap<BECPNode, Integer> donatedCache = message.getDonatedCache();
		Multimap<BECPNode, Integer> mainCache_d = message.getMainCache_d();
		Multimap<BECPNode, Integer> historyCache = node.getHistoryCache();
	    
		Multimap<BECPNode, Integer> D1 = ArrayListMultimap.create();
	    for (Map.Entry<BECPNode, Integer> entry : donatedCache.entries()) { // detect and remove the duplicates from case 1
	        if (historyCache.containsKey(entry.getKey())) {
	            D1.put(entry.getKey(), entry.getValue());
	        }
	    }
	    donatedCache.keys().removeAll(D1.keys());
	    
	    Multimap<BECPNode, Integer> D2 = ArrayListMultimap.create();
	    for (Map.Entry<BECPNode, Integer> entry : donatedCache.entries()) { // detect and remove the duplicates from case 1
	        if (node.getMainCache().containsKey(entry.getKey())) {
	            D2.put(entry.getKey(), entry.getValue());
	        }
	    }
	    donatedCache.keys().removeAll(D2.keys());
	    
	    Multimap<BECPNode, Integer> D3 = ArrayListMultimap.create();
	    for (Map.Entry<BECPNode, Integer> entry : node.getMainCache().entries()) { // detect and remove the duplicates from case 1
	        if (mainCache_d.containsKey(entry.getKey())) {
	            D3.put(entry.getKey(), entry.getValue());
	        }
	    }
	    node.getMainCache().keys().removeAll(D3.keys());
	    
	    Multimap<BECPNode, Integer> temporaryCache = ArrayListMultimap.create(); // create a temporary cache
	    temporaryCache.putAll(node.getMainCache());
	    temporaryCache.putAll(message.getDonatedCache());
	    
	    while (temporaryCache.size() > BECPScenario.NEIGHBOR_CACHE_SIZE) { // remove the oldest entry in temporaryCache and add it to reserveCache
	    	long currentTime = node.getCycleNumber();
	        Map.Entry<BECPNode, Integer> oldestEntry = temporaryCache
	                .entries()
	                .stream()
	                .max((e1, e2) -> Long.compare(
	                    currentTime - e1.getValue(), 
	                    currentTime - e2.getValue())
	                ) 
	                .orElse(null);

	            if (oldestEntry != null) {
	            	temporaryCache.remove(oldestEntry.getKey(), oldestEntry.getValue());
	            	node.getReserveCache().put(oldestEntry.getKey(), oldestEntry.getValue());
	            }
	    }
	    while ((temporaryCache.size() < BECPScenario.NEIGHBOR_CACHE_SIZE) && (node.getReserveCache().size() > 0)) { // remove the oldest entry in reserveCache and add it to temporaryCache
	    	long currentTime = node.getCycleNumber(); 
	    	Map.Entry<BECPNode, Integer> oldestEntry = node.getReserveCache()
	                .entries()
	                .stream()
	                .max((e1, e2) -> Long.compare(
	                    currentTime - e1.getValue(), 
	                    currentTime - e2.getValue())
	                )
	                .orElse(null);

	            if (oldestEntry != null) {
	                node.getReserveCache().remove(oldestEntry.getKey(), oldestEntry.getValue());
	                temporaryCache.put(oldestEntry.getKey(), oldestEntry.getValue());
	            }
	    }
	    while (temporaryCache.size() < BECPScenario.NEIGHBOR_CACHE_SIZE) { // select a random entry from the duplicates and add it to temporaryCache
	    	Multimap<BECPNode, Integer> selectedMap = null;
	    	List<Multimap<BECPNode, Integer>> mapList = Arrays.asList(D1, D2, D3);

	    	while ((selectedMap == null || selectedMap.isEmpty()) && mapList.stream().anyMatch(map -> !map.isEmpty())) {
	    	    selectedMap = mapList.get(randomnessEngine.nextInt(mapList.size()));
	    	}

	    	if (selectedMap != null && !selectedMap.isEmpty()) {
	    	    List<Map.Entry<BECPNode, Integer>> entries = new ArrayList<>(selectedMap.entries());
	    	    Map.Entry<BECPNode, Integer> randomEntry = entries.get(randomnessEngine.nextInt(entries.size()));

	    	    temporaryCache.put(randomEntry.getKey(), randomEntry.getValue());
	    	} else {
	    	    System.out.println("No valid map or entries available.");
	    	}
	    }
	    node.getMainCache().clear();
	    node.getMainCache().putAll(temporaryCache); //update local main cache
	}

private boolean finalVoteWaitingPeriodElapsed(BECPNode peer, BECPBlock block) {
    if (PTP_VOTE_GATE || FINAL_VOTE_WAIT_SECONDS == 0.0) return true;

    int height = block.getHeight();
    if (peer.getPersistentFinalVote(height) != null) {
        finalVoteFirstSeenTimes.remove(height);
        return true;
    }

    double now = peer.getSimulator().getSimulationTime();
    double firstSeen = finalVoteFirstSeenTimes.computeIfAbsent(height, ignored -> now);
    return now - firstSeen >= FINAL_VOTE_WAIT_SECONDS;
}

	private void advanceReadyFinalConfirmations(BECPNode peer) {
		if (peer.isCrashed) {
			finalVoteFirstSeenTimes.clear();
			return;
		}
		if (!PROMPT_FINAL_VOTES) return;
		List<BECPBlock> blocks = new ArrayList<>(peer.getBlockLocalCache().values());
		blocks.sort(Comparator.comparingInt(BECPBlock::getHeight));
		for (BECPBlock block : blocks) {
			if (peer.getBlockLocalCache().get(block.getHeight()) != block) continue;
			if (block.getState() == BECPBlock.State.COMMIT) {
				finalVoteFirstSeenTimes.remove(block.getHeight());
				continue;
			}
			// Waiting can overlap processing of the parent.
			boolean fixedWaitElapsed = finalVoteWaitingPeriodElapsed(peer, block);
			if ((PTP_VOTE_GATE && block.getState() != BECPBlock.State.CONFIRMATION) || !isParentCommittedLocally(peer, block)) continue;
			MembershipSnapshot snapshot = peer.getOrCreateMembershipSnapshot(block.getHeight());
			if (!snapshot.containsMember(peer.getNodeID())) {
				throw new IllegalStateException("Node outside voting membership.");
			}

			Hash savedVote = peer.getPersistentFinalVote(block.getHeight());
			if ((savedVote == null || savedVote == block.getHash()) && fixedWaitElapsed && peer.recordPersistentFinalVote(block.getHeight(), block)) {
				peer.recordFinalConfirmation(block.getHeight(), block, peer.getNodeID());
			}
			learnQuorumCandidate(block, peer);
		}
	}

	private void learnQuorumCandidate(BECPBlock candidate, BECPNode peer) {
		if (candidate == null || candidate.getHeight() < 1) return;
		int height = candidate.getHeight();
		MembershipSnapshot snapshot = peer.getMembershipSnapshot(height);
		if (snapshot == null || peer.getFinalConfirmationCount(height, candidate) < snapshot.getQuorumSize()) return;

		for (BECPBlock committed : peer.getLocalLedger()) {
			if (committed.getHeight() == height) {
				if (committed.getHash() != candidate.getHash()) {
					throw new IllegalStateException("Conflicting quorum at height " + height);
				}
				return;
			}
		}
		if (!isParentCommittedLocally(peer, candidate)) return;

		HashMap<Integer, BECPBlock> cache = peer.getBlockLocalCache();
		BECPBlock previous = cache.get(height);
		boolean replacesFork = previous != null && previous.getHash() != candidate.getHash();
		if (replacesFork) resolveFork(cache, previous, peer);
		BECPBlock learned = previous != null && !replacesFork ? previous : candidate.clone();
		learned.setState(BECPBlock.State.COMMIT);
		cache.put(height, learned);
		this.confirmedBlocks.add((B) learned);
		peer.addToLocalLedger(learned);
		finalVoteFirstSeenTimes.remove(height);
		orderLedger(peer, peer.getLocalLedger());
		BECPScenario.consensusTimes.add(peer.getSimulator().getSimulationTime() - learned.getCreationTime());
		if (height > peer.getLastConfirmedBlock().getHeight()) peer.setLastConfirmedBlock(learned);
		if (replacesFork || height > peer.getCurrentPreferredBlock().getHeight()) peer.setCurrentPreferredBlock(learned);
		setCurrentMainChainHead(this.confirmedBlocks);
		if (WRITE_CONSENSUS_LOGS && writer != null) {
			writer.println("Consensus occurred in node " + peer.getNodeID() + " for the block "
					+ height + " at " + peer.getSimulator().getSimulationTime() + " with "
					+ peer.getFinalConfirmationCount(height, learned) + "/"
					+ snapshot.getQuorumSize() + " final confirmations.");
			writer.flush();
		}
	}
	
	/**
	 * Resolves duplication issues in the blockLocalCache for a BECPNode.
	 *
	 * @param peerBlockLocalCache  The HashMap containing Hash-to-BECPBlock mappings for the peer node.
	 * @param blockSender          The BECPBlock sent by another node for resolution.
	 * @param peer                 The BECPNode receiving and resolving the duplication.
	 */
	private void resolveDuplication(final BECPBlock blockSender, final BECPNode peer){
		if(removedCachedBlocks.contains(blockSender.getHeight())) {
			return;
		}
		/*
		* A committed height is immutable.
		* Once this node has committed a block at height h,
		* no received candidate at h may replace or modify it.
		*/
		for (BECPBlock committedBlock : peer.getLocalLedger()) {
			if (committedBlock.getHeight() == blockSender.getHeight()) {
				return;
			}
		}
		Hash persistentFinalVote = peer.getPersistentFinalVote(blockSender.getHeight());
		if (persistentFinalVote != null && persistentFinalVote != blockSender.getHash()) {
			return;
		}
		// Check if the peerBlockLocalCache contains a block with the same ID as the received block.
		HashMap<Integer, BECPBlock> peerBlockLocalCache = peer.getBlockLocalCache();
		if((peerBlockLocalCache.containsKey(blockSender.getHeight()))){ // Resolve duplicate blocks.
    		BECPBlock blockPeer = peerBlockLocalCache.get(blockSender.getHeight());
            // Check if cycle number and creator node ID match for both blocks. (the own block)
    		if((blockSender.getCycleNumber()==blockPeer.getCycleNumber()) && (blockSender.getCreator().getNodeID())==blockPeer.getCreator().getNodeID()){
                // Update values in the existing block in case of a match.
    			blockPeer.setVPropagation(blockPeer.getVPropagation() + blockSender.getVPropagation());
                blockPeer.setWPropagation(blockPeer.getWPropagation() + blockSender.getWPropagation());
                blockPeer.setVAgreement(blockPeer.getVAgreement() + blockSender.getVAgreement());
                blockPeer.setWAgreement(blockPeer.getWAgreement() + blockSender.getWAgreement());
            }else if((((blockSender.getCycleNumber()==blockPeer.getCycleNumber()) && (blockSender.getCreator().getNodeID()<blockPeer.getCreator().getNodeID())))||(blockSender.getCycleNumber()<blockPeer.getCycleNumber())){
                // Remove the existing block and add the received block if conditions are met.
            	resolveFork(peerBlockLocalCache, blockPeer, peer); // remove the invalid block and its children from the local block cache.
            	//peerBlockLocalCache.remove(blockPeer.getHeight());
				adoptUnconfirmedCandidate(blockSender, peer, peerBlockLocalCache);
            }
        }else{
            // Add the received block to the cache if conditions are met.
        	if((blockSender.getHeight()==1)||((blockSender.getHeight()==peer.getCurrentPreferredBlock().getHeight()+1)&&(blockSender.getParent().getCreator().nodeID==peer.getCurrentPreferredBlock().getCreator().nodeID))) {
				adoptUnconfirmedCandidate(blockSender, peer, peerBlockLocalCache);
        	}
        }
    }
	private void adoptUnconfirmedCandidate(BECPBlock incoming, BECPNode peer, HashMap<Integer, BECPBlock> cache) {
		BECPBlock local = incoming.clone();
		// Aggregation mass is retained; readiness is local.
		local.setState(BECPBlock.State.PROPAGATION);
		if (tempJoinedEvent.containsKey(incoming)) {
			tempJoinedEvent.remove(incoming);
			tempJoinedEvent.put(local, local);
		} else {
			local.setVPropagation(local.getVPropagation() + 1.0);
		}

		cache.put(local.getHeight(), local);
		peer.setBlockLocalCache(cache);
		peer.setCurrentPreferredBlock(local);
	}
	/**
	 * Resolves a blockchain fork by recursively removing all blocks in the forked branch 
	 * starting from the specified block. This method updates the local block cache to 
	 * reflect the removal of the entire branch.
	 *
	 * @param peerBlockLocalCache the local cache of blocks, keyed by block height.
	 * @param blockPeer the block from which the forked branch starts.
	 * @param peer the node that contains the blockPeer.
	 */
	private static void resolveFork(HashMap<Integer, BECPBlock> peerBlockLocalCache, BECPBlock blockPeer, BECPNode peer) {
	    if (isBlockCommittedLocally(peer, blockPeer)) {
			throw new IllegalStateException(
					"Safety violation: attempted to remove committed block "
					+ "at height "
					+ blockPeer.getHeight()
					+ " from node "
					+ peer.getNodeID()
					+ ".");
		}

		HashSet<BECPBlock> children = blockPeer.getChildren();
	    int descendentNumber = 0;
	    
	    for (BECPBlock child : children) {
	        resolveFork(peerBlockLocalCache, child, peer);
	        descendentNumber++;
	    }

	    HashMap<Integer, Metadata> blockMap = BECPScenario.peerBlockMap.getOrDefault(peer.nodeID, new HashMap<>());
	    
	    Metadata metadata = blockMap.getOrDefault(blockPeer.getHeight(), new Metadata());
	    metadata.addTimes();  // Increment call count
	    metadata.addHeight(descendentNumber);  // Add descendant height

	    blockMap.put(blockPeer.getHeight(), metadata);  // Update the blockMap

	    BECPScenario.peerBlockMap.put(peer.nodeID, blockMap);  // Update peerBlockMap

	    // Remove the block from the local cache
	    peerBlockLocalCache.remove(blockPeer.getHeight());
	}

	/**
	 * Determines whether a BECPBlock should be added to the blockLocalCache of a BECPNode.
	 *
	 * @param peer          The BECPNode receiving and processing the block.
	 * @param blockSender   The BECPBlock being considered for addition to the cache.
	 * @return              True if the block should be added, false otherwise.
	 */
    public boolean shouldAddToCache(BECPNode peer, BECPBlock blockSender) {
        // Check if the parent hash of the block matches the hash of the last confirmed block.
    	if(blockSender.getParent().hashCode()==peer.getLastConfirmedBlock().hashCode()) { //check if it's directly connected to the last confirmed block.
    		return true;
    	} else if(blockSender.getParent().hashCode()!=peer.getLastConfirmedBlock().hashCode()){ 
            // Iterate through the blockLocalCache and check if the block is connected to an unaccomplished block.
    		for(BECPBlock block:peer.getBlockLocalCache().values()) {
    			if((block.hashCode()==blockSender.getParent().hashCode())&&(!this.confirmedBlocks.contains(block))) { // check if it's connected to an unaccomplished block.
    				return true;
    			}
    		}
    	}
    		
        return false;
    }

	private static boolean isBlockCommittedLocally(BECPNode peer, BECPBlock block) {
		if (block == null) {
			return false;
		}

		for (BECPBlock committedBlock : peer.getLocalLedger()) {
			if (committedBlock.getHeight() == block.getHeight() && committedBlock.getHash() == block.getHash() && committedBlock.getState() == BECPBlock.State.COMMIT) {
				return true;
			}
		}

		return false;
	}

	private void mergeRecoveredLedger(BECPNode peer, LinkedHashSet<BECPBlock> recoveredLedger) {
		if (recoveredLedger == null) {
			return;
		}

		List<BECPBlock> recoveredBlocks = new ArrayList<>(recoveredLedger);
		recoveredBlocks.sort(Comparator.comparingInt(BECPBlock::getHeight));

		for (BECPBlock recoveredBlock : recoveredBlocks) {
			if (recoveredBlock.getState() != BECPBlock.State.COMMIT) {
				throw new IllegalStateException(
						"Recovery ledger contains a non-committed block "
						+ "at height "
						+ recoveredBlock.getHeight()
						+ ".");
			}

			BECPBlock localBlockAtHeight = null;
			for (BECPBlock localBlock : peer.getLocalLedger()) {
				if (localBlock.getHeight() == recoveredBlock.getHeight()) {
					localBlockAtHeight = localBlock;
					break;
				}
			}

			if (localBlockAtHeight != null) {
				/*
				* The node already committed something at this height.
				* It may never be replaced.
				*/
				if (localBlockAtHeight.getHash() != recoveredBlock.getHash()) {
					throw new IllegalStateException(
							"Safety violation: recovery attempted to replace "
							+ "committed block at height "
							+ recoveredBlock.getHeight()
							+ " in node "
							+ peer.getNodeID()
							+ ".");
				}

				// Same committed block already present.
				continue;
			}

			/*
			* Genesis is the only committed block without a parent.
			*/
			if (recoveredBlock.getHeight() == 0) {
				peer.addToLocalLedger(recoveredBlock);
				continue;
			}

			/*
			* A recovered committed child may be added only after
			* its parent is already committed locally.
			*/
			if (!isParentCommittedLocally(peer, recoveredBlock)) {
				throw new IllegalStateException(
						"Safety violation: recovery attempted to add block "
						+ recoveredBlock.getHeight()
						+ " before its parent was committed in node "
						+ peer.getNodeID()
						+ ".");
			}

			peer.addToLocalLedger(recoveredBlock);
		}

		orderLedger(peer, peer.getLocalLedger());
		BECPBlock highestCommittedBlock = null;
		for (BECPBlock committedBlock : peer.getLocalLedger()) {
			if (highestCommittedBlock == null || committedBlock.getHeight() > highestCommittedBlock.getHeight()) {
				highestCommittedBlock = committedBlock;
			}
		}

		if (highestCommittedBlock != null) {
			peer.setLastConfirmedBlock(highestCommittedBlock);
		}
	}

	private boolean isParentCommittedLocally(BECPNode peer, BECPBlock block) {
    	BECPBlock parent = block.getParent();
    	return isBlockCommittedLocally(peer, parent);
	}

    /**
     * Orders the local ledger of a BECPNode based on the height of the blocks.
     *
     * @param peer        The BECPNode for which the local ledger is ordered.
     * @param localLedger The LinkedHashSet representing the local ledger of the BECPNode.
     */
	private void orderLedger(BECPNode peer, LinkedHashSet<BECPBlock> localLedger) {
        class BlockHeightComparator implements Comparator<BECPBlock> {
            @Override
            public int compare(BECPBlock block1, BECPBlock block2) {
                int height1 = block1.getHeight();
                int height2 = block2.getHeight();
                return Integer.compare(height1, height2);
            }
        }
        List<BECPBlock> blockList = new ArrayList<>(localLedger);
        Collections.sort(blockList, new BlockHeightComparator());	
        peer.getLocalLedger().clear();
        peer.getLocalLedger().addAll(blockList);
	}
	/**
	 * Calculates the average of the elements in the given ArrayList of Doubles.
	 *
	 * @param list The ArrayList of Doubles for which the average is calculated.
	 * @return The average of the elements in the ArrayList.
	 */
	private double getAverage(final ArrayList<Double> list) {
		double average = 0;
		for(double e:list) {
			average +=e;
		}
		return average/list.size();
	}
	/**
	 * Calculates the standard error of the elements in the given ArrayList of Doubles.
	 *
	 * @param list The ArrayList of Doubles for which the standard error is calculated.
	 * @return The standard error of the elements in the ArrayList.
	 * @throws IllegalArgumentException if the list has less than two elements.
	 */
	private double getSE(final ArrayList<Double> list) {
	    if (list.size() <= 1) {
	        throw new IllegalArgumentException("List should have at least two elements for standard error calculation.");
	    }
	    double sum = 0;
	    double average = getAverage(list);
	    for (int i = 0; i < list.size(); i++) {
	        sum += Math.pow(list.get(i) - average, 2);
	    }
	    return Math.sqrt(sum / (list.size() - 1)) / Math.sqrt(list.size());
	}

	private void detectConvergence(final BECPNode peer, final int cycleNumber, final RandomnessEngine randomnessEngine) {
		ArrayList<Double> listedQueue; // used temporary instead of arpQueue.
		switch(peer.getState()) {
			case AGGREGATION:
				ArrayList<Double> estimateValues = new ArrayList<>(); // p.e
				for(Integer processID : peer.getP().keySet()) {
					Process process = peer.getP().get(processID);
					double estimateValue = process.getValue()/process.getWeight();
					if(!Double.isNaN(estimateValue)&&Double.isFinite(estimateValue)) {
						estimateValues.add(estimateValue);
					}
				}
				double average = getAverage(estimateValues); // Calculates the mean of the estimation values for the processes.
				if(peer.getArpQueue().size() == QUEUE_SIZE){ // check if the queue is full.
                	peer.getArpQueue().poll();
                	peer.getArpQueue().add(average); 
                }else {
                	peer.getArpQueue().add(average); 
                }
				listedQueue = convertToListQueue(peer.getArpQueue());
				if(listedQueue.size()>1 && getSE(listedQueue)<EPSILON_1) { // Detect local convergence.
					aggregationCyclesARP++;
					if(aggregationCyclesARP==MIN_CONSECUTIVE_CYCLES_THRESHOLD) {
						//System.out.println("Detect local convergence in node "+peer.getNodeID()+" at epoch "+peer.getL());
						if(getSE(estimateValues)>EPSILON_2) { // Detect divergence.
							//System.out.println("Detected a divergence in node "+peer.getNodeID()+" at epoch "+peer.getL());
							BECPScenario.restart(peer.getL()+1, peer, cycleNumber); // Start a new epoch.
						}else{ // Make transition to CONSENSUS phase.
							if(BECPScenario.FAlpha(peer.nodeID, cycleNumber)<peer.getC().getIdentifier()) {
								peer.getC().setIdentifier(BECPScenario.FAlpha(peer.nodeID, cycleNumber));
								peer.getC().setValue(1);
								peer.getC().setWeight(1);
							}else {
								double value = peer.getC().getValue();
								peer.getC().setValue(value+1);
							}
							peer.setState(BECPNode.State.CONSENSUS);
						}
						aggregationCyclesARP=0;
					}
				}else {
					aggregationCyclesARP=0; // reset the counter.
				}
				break;
			case CONSENSUS:
				double estimate = peer.getC().getValue()/peer.getC().getWeight();
				if(!Double.isNaN(estimate)&&Double.isFinite(estimate)) {
	                if(peer.getArpQueue().size() == QUEUE_SIZE){ // if the queue is full.
	                	peer.getArpQueue().poll();
	                	peer.getArpQueue().add(estimate); 
	                }else{
	                	peer.getArpQueue().add(estimate); 
	                	if(peer.getArpQueue().size()==1) {
	                    	break;
	                    }
	                }
				}
				listedQueue = convertToListQueue(peer.getArpQueue());
				if(listedQueue.size()>1 && getSE(listedQueue)<EPSILON_1) { // Detect global convergence.
					consensusCyclesARP++;
					if(consensusCyclesARP==MIN_CONSECUTIVE_CYCLES_THRESHOLD) {
						//System.out.println("Detected a global convergence in node "+peer.getNodeID()+" at epoch "+peer.getL());
						consensusCyclesARP=0;
						if(peer.getL()>0&&peer.nodeID==10) {
			               	System.out.println("epoch "+peer.getL());
			        		//System.out.println("node "+peer.nodeID+": "+"process A"+", "+peer.getA().getValue()/peer.getA().getWeight());
			        		//System.out.println("node "+peer.nodeID+": "+"process C "+peer.getC().getIdentifier()+", "+peer.getC().getValue()/peer.getC().getWeight());
			            	for(Integer p:peer.getP().keySet()) {
			            		System.out.println("node "+peer.nodeID+": "+"process "+peer.getP().get(p).getIdentifier()+", "+peer.getP().get(p).getValue()/peer.getP().get(p).getWeight());
			            	}
			            	System.out.println("---------");
			        	}
						BECPScenario.restart(peer.getL()+1, peer, cycleNumber); // Start a new epoch.
					}
				}else {
					consensusCyclesARP=0; // reset the counter.
				}
				break;
		}
	}
    
	private void resolveEpoch(final BECPNode peer, final int cycleNumber, BECPBlockGossip<B> blockGossip, final RandomnessEngine randomnessEngine) {
    	switch (blockGossip.getGossipType()){
    		case PUSH:
    			BECPPush<B> senderPush = (BECPPush<B>) blockGossip;
    			if(senderPush.getL()>peer.getL()) { // New epoch discovered.
    				BECPScenario.restart(senderPush.getL(), peer, cycleNumber);
    				break; // ADDED
    				//System.out.println("new epoch "+senderPush.getL()+" discovered at node "+peer.getNodeID());
    			}
    			if(senderPush.getL()==peer.getL()) { // Resolve seed elements.
    				if(senderPush.getA().getIdentifier()<peer.getA().getIdentifier()) {
    					peer.getA().setIdentifier(senderPush.getA().getIdentifier());
    					peer.getA().setValue(BECPScenario.A_V_I);
    					peer.getA().setWeight(0);
    				}
    				if(senderPush.getC().getIdentifier()<peer.getC().getIdentifier()) {
    					peer.getC().setIdentifier(senderPush.getC().getIdentifier());
    					peer.getC().setValue(0);
    					peer.getC().setWeight(0);
    					if(peer.getState()==BECPNode.State.CONSENSUS) {
    						peer.getC().setValue(1);
    					}
    				}
    				for (Integer pEntry : peer.getP().keySet()) {
    					if (senderPush.getP().get(pEntry).getIdentifier() < peer.getP().get(pEntry).getIdentifier()) { // compares same process IDs.
    						peer.getP().get(pEntry).setIdentifier(senderPush.getP().get(pEntry).getIdentifier());
    						peer.getP().get(pEntry).setValue(1);
    						peer.getP().get(pEntry).setWeight(0);
				        }
    				}
    			}
    			break;
    		case PULL:
    			BECPPull<B> senderPull = (BECPPull<B>) blockGossip;
    			if(senderPull.getL()>peer.getL()) { // New epoch discovered.
    				BECPScenario.restart(senderPull.getL(), peer, cycleNumber);
    				break; // ADDED
    				//System.out.println("new epoch "+senderPull.getL()+" discovered at node "+peer.getNodeID());
    			}
    			if(senderPull.getL()==peer.getL()) { // Resolve seed elements.
    				if(senderPull.getA().getIdentifier()<peer.getA().getIdentifier()) {
    					peer.getA().setIdentifier(senderPull.getA().getIdentifier());
    					peer.getA().setValue(BECPScenario.A_V_I);
    					peer.getA().setWeight(0);
    				}
    				if(senderPull.getC().getIdentifier()<peer.getC().getIdentifier()) {
    					peer.getC().setIdentifier(senderPull.getC().getIdentifier());
    					peer.getC().setValue(0);
    					peer.getC().setWeight(0);
    					if(peer.getState()==BECPNode.State.CONSENSUS) {
    						peer.getC().setValue(1);
    					}
    				}
    				for (Integer pEntry : peer.getP().keySet()) {
    					if (senderPull.getP().get(pEntry).getIdentifier() < peer.getP().get(pEntry).getIdentifier()) { // compares same process IDs.
    						peer.getP().get(pEntry).setIdentifier(senderPull.getP().get(pEntry).getIdentifier());
    						peer.getP().get(pEntry).setValue(1);
    						peer.getP().get(pEntry).setWeight(0);
				        }
    				}
    			}
    			break;
    	}
    }
    
	private double coefficientOfVariance(final Queue<ArrayList<Double>> queue) {
        // Step 1: Calculate the arithmetic mean (average).
        float sum1 = 0, sum2 = 0;
        for (ArrayList<Double> pair : queue) {
            sum1 += pair.get(0);
            sum2 += pair.get(1);
        }
        float mean1 = sum1 / queue.size();
        float mean2 = sum2 / queue.size();

        // Step 2: Calculate the standard deviation.
        float sumOfSquaredDifferences1 = 0, sumOfSquaredDifferences2 = 0;
        for (ArrayList<Double> pair : queue) {
        	double diff1 = pair.get(0) - mean1;
        	double diff2 = pair.get(1) - mean2;
            sumOfSquaredDifferences1 += diff1 * diff1;
            sumOfSquaredDifferences2 += diff2 * diff2;
        }
        float variance1 = sumOfSquaredDifferences1 / queue.size();
        float variance2 = sumOfSquaredDifferences2 / queue.size();
        double standardDeviation1 = Math.sqrt(variance1);
        double standardDeviation2 = Math.sqrt(variance2);

        // Step 3: Calculate the coefficient of variance for both components.
        double coefficientOfVariance1 = standardDeviation1 / mean1;
        double coefficientOfVariance2 = standardDeviation2 / mean2;

        // Calculate the overall coefficient of variance (you can choose to use either component).
        double overallCoefficientOfVariance = (coefficientOfVariance1 + coefficientOfVariance2) / 2;

        return overallCoefficientOfVariance;
    }
    
	private ArrayList<Double> convertToListQueue(Queue<Double> queue) {
        ArrayList<Double> arrayList = new ArrayList<>(queue.size());
        for (Double element : queue) {
            arrayList.add(element);
        }
        return arrayList;
	}
	
	private HashMap<Integer, Process> copyP(BECPNode peer, HashMap<Integer,Process> copiedP) {
        for (Integer processID : peer.getP().keySet()) {
        	Process process = peer.getP().get(processID);
            Process clonedProcess = process.clone(); 
            copiedP.put(processID, clonedProcess);
        }
		return copiedP;
	}
	
    // Method to release an ArrayList back to the pool.
    private void releaseArrayListToPool1(final ArrayList<BECPNode> arrayList) {
        arrayList.clear(); // Clear the ArrayList before returning it to the pool.
        arrayListPool1.push(arrayList);
    }
    // Method to get an ArrayList from the pool or create a new one if the pool is empty.
    private ArrayList<BECPNode> getArrayListFromPool1() {
        return arrayListPool1.isEmpty() ? new ArrayList<>() : arrayListPool1.pop();
    }
    private void releaseArrayListToPool2(final HashMap<Integer, BECPBlock> arrayList) {
        arrayList.clear();
        arrayListPool2.push(arrayList);
    }
    private HashMap<Integer, BECPBlock> getArrayListFromPool2() {
        return arrayListPool2.isEmpty() ? new HashMap<Integer, BECPBlock>() : arrayListPool2.pop();
    }
    private void releaseArrayListToPool3(final HashMap<Integer, Process> arrayList) {
    	arrayList.clear();
        arrayListPool3.add(arrayList);
    }
    private HashMap<Integer, Process> getArrayListFromPool3() {
        return arrayListPool3.isEmpty() ? new HashMap<>() : arrayListPool3.pop();
    }
    private void releaseArrayListToPool4(final Multimap<BECPNode, Integer> arrayList) {
    	arrayList.clear();
        arrayListPool4.add(arrayList);
    }
    private Multimap<BECPNode, Integer> getArrayListFromPool4() {
        return arrayListPool4.isEmpty() ? ArrayListMultimap.create() : arrayListPool4.pop();
    }
    private void releaseArrayListToPool5(final Multimap<BECPNode, Integer> arrayList) {
    	arrayList.clear();
        arrayListPool5.add(arrayList);
    }
    private Multimap<BECPNode, Integer> getArrayListFromPool5() {
        return arrayListPool5.isEmpty() ? ArrayListMultimap.create() : arrayListPool5.pop();
    }
    private void releaseArrayListToPool6(final Multimap<BECPNode, Integer> arrayList) {
    	arrayList.clear();
        arrayListPool6.add(arrayList);
    }
    private Multimap<BECPNode, Integer> getArrayListFromPool6() {
        return arrayListPool6.isEmpty() ? ArrayListMultimap.create() : arrayListPool6.pop();
    }
    private void releaseArrayListToPool7(final ArrayList<BECPNode> arrayList) {
    	arrayList.clear();
        arrayListPool7.add(arrayList);
    }
    private ArrayList<BECPNode> getArrayListFromPool7() {
        return arrayListPool7.isEmpty() ? new ArrayList<>() : arrayListPool7.pop();
    }
    
    /**
     * Sets the currentMainChainHead based on the provided HashSet of confirmed blocks.
     *
     * @param confirmedBlocks The HashSet of confirmed blocks to determine the currentMainChainHead.
     */
    public void setCurrentMainChainHead(final HashSet<B> confirmedBlocks) {
        B maxHeightBlock = null;
        int maxHeight = Integer.MIN_VALUE;

        for (B block : confirmedBlocks) {
            int height = block.getHeight();
            if (height > maxHeight) {
                maxHeight = height;
                maxHeightBlock = block;
            }
        }
        this.currentMainChainHead = maxHeightBlock;

    }
    /**
     * Retrieves a random neighbor node for the Node Cache Protocol (NCP).
     * The function getNode() 
     * @param peer The reference node used to obtain neighboring nodes.
     * @param randomnessEngine The engine providing randomness for node selection.
     * @return A neighboring BECPNode selected randomly for gossiping.
     */
    private BECPNode getRandomNeighbor(final BECPNode peer, final RandomnessEngine randomnessEngine) {
        ArrayList<BECPNode> cache = peer.getNeighborsLocalCache();

        if (cache == null || cache.isEmpty()) {
            System.out.println("No valid neighbors available!");
            return null;
        }

        BECPNode randomNeighbor = cache.get(randomnessEngine.nextInt(cache.size()));

        if (randomNeighbor == peer) {
            System.out.println("Destination is the same as the sender!");
            return null;
        }

        return randomNeighbor;
    }
    
    /**
     * Retrieves a random neighbor node for the Enhanced Expander Membership Protocol (EMP+).
     * The function getNode() 
     * @param peer The reference node used to obtain neighboring nodes.
     * @param cache A multimap representing the main cache of nodes, where the key is a {@code BECPNode} object 
     *              representing the neighboring node, and the value is its created time.
     * @param randomnessEngine The engine providing randomness for node selection.
     * @return A neighboring BECPNode selected randomly for gossiping.
     */
    private BECPNode getForwardRandomNeighbor(final BECPNode peer, final BECPNode sender, final Multimap<BECPNode, Integer> peerCache, final RandomnessEngine randomnessEngine) { // cache: [key: age, value: NodeID]
    	BECPNode randomNeighbor = null;
        // filtering out peer and sender
        List<Map.Entry<BECPNode, Integer>> eligibleEntries = peerCache.entries().stream()
                .filter(entry -> !entry.getKey().equals(peer) && !entry.getKey().equals(sender))
                .collect(Collectors.toList());
        if (eligibleEntries.isEmpty()) {
            System.out.println("No eligible neighbors are available!");
            return null;
        }
        
        int randomIndex = randomnessEngine.nextInt(eligibleEntries.size());
        Map.Entry<BECPNode, Integer> randomEntry = eligibleEntries.get(randomIndex);

        randomNeighbor = randomEntry.getKey();
        
        return randomNeighbor;
    }

    private BECPNode getForwardRandomNeighbor(final BECPNode peer, final BECPNode sender, final RandomnessEngine randomnessEngine) { 
    	BECPNode randomNeighbor = null;
        // filtering out peer and sender
        List<BECPNode> eligibleEntries = peer.getNeighborsLocalCache().stream()
                .filter(entry -> !entry.equals(peer) && !entry.equals(sender))
                .collect(Collectors.toList());
        if (eligibleEntries.isEmpty()) {
            System.out.println("No eligible neighbors are available!");
            return null;
        }
        
        int randomIndex = randomnessEngine.nextInt(eligibleEntries.size());
        randomNeighbor = eligibleEntries.get(randomIndex);
        
        return randomNeighbor;
    }
    
    public ArrayList<BECPNode> union(final ArrayList<BECPNode> list1, final BECPNode node) {
        // Create a HashSet from list1.
        HashSet<BECPNode> set = new HashSet<>(list1);
        // Add elements from list2 to the set and result list.
        ArrayList<BECPNode> result = new ArrayList<>(list1);
        if (!set.contains(node)) {
            result.add(node);
            set.add(node);
        }

        return result;
    }

    public ArrayList<BECPNode> union(final ArrayList<BECPNode> list1, final ArrayList<BECPNode> list2) {
        // Create a HashSet from list1.
        HashSet<BECPNode> set = new HashSet<>(list1);
        // Add elements from list2 to the set and result list.
        ArrayList<BECPNode> result = new ArrayList<>(list1);
        for (BECPNode element:list2) {
            if (!set.contains(element)) {
                result.add(element);
                set.add(element);
            }
        }

        return result;
    }
	/**
	 * Trims the local cache of neighbors for a BECPNode to the specified maximum size.
	 *
	 * @param maxSize              The maximum size to which the local cache should be trimmed.
	 * @param neighborsLocalCache  The ArrayList containing neighbors to be trimmed.
	 */
    private void trimCache(final int maxSize, final ArrayList<BECPNode> neighborsLocalCache, final RandomnessEngine randomnessEngine) {
        while (neighborsLocalCache.size() > maxSize){
            int randomIndex = randomnessEngine.nextInt(neighborsLocalCache.size()); // pick a random node to remove.
            neighborsLocalCache.remove(randomIndex);
        }
    }
	/**
	 * Calculates the total size of blocks in the provided blockLocalCache.
	 *
	 * @param blockLocalCache  The HashMap containing Hash-to-BECPBlock mappings.
	 * @return The total size of all non-null BECPBlocks in the blockLocalCache.
	 */
    private int getSizeOfBlocks(final HashMap<Integer, BECPBlock> blockLocalCache){
        if (blockLocalCache == null) {
            return 0; 
        }

        return blockLocalCache.values()
                .stream()
                .filter(Objects::nonNull)
                .mapToInt(BECPBlock::getSize)
                .sum();
    }

    @Override
    public boolean isBlockFinalized(B block) {
        return false;
    }

    @Override
    public boolean isTxFinalized(T tx) {
        return false;
    }

    @Override
    public int getNumOfFinalizedBlocks() {
        return 0;
    }

    @Override
    public int getNumOfFinalizedTxs() {
        return 0;
    }
    
    @Override
    public void newIncomingBlock(final B block) {

    }

    /**
     * @param block
     * @return
     */
    @Override
    public boolean isBlockConfirmed(final B block) {
        return false;
    }

    /**
     * @param block
     * @return
     */
    @Override
    public boolean isBlockValid(final B block) {
        return false;
    }

    public double getNumAllParticipants() {
        return this.numOfParticipants;
    }

    @Override
    protected void updateChain() {
        // nothing for this consensus algorithm
    }
}
